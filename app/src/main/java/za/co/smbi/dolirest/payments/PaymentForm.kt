package za.co.smbi.dolirest.payments

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import za.co.smbi.dolirest.clients.FormField
import za.co.smbi.dolirest.clients.SuggestField
import za.co.smbi.dolirest.errorText
import za.co.smbi.dolirest.invoices.PastAndPresentDates
import za.co.smbi.dolirest.invoices.defaultOption
import za.co.smbi.dolirest.invoices.formatDate
import za.co.smbi.dolirest.invoices.isFutureDate
import za.co.smbi.dolirest.invoices.localToPicker
import za.co.smbi.dolirest.invoices.money
import za.co.smbi.dolirest.invoices.optionChoices
import za.co.smbi.dolirest.invoices.optionId
import za.co.smbi.dolirest.invoices.optionLabel
import za.co.smbi.dolirest.invoices.paymentPayload
import za.co.smbi.dolirest.invoices.pickerToLocal
import za.co.smbi.dolirest.invoices.startOfToday
import za.co.smbi.dolirest.invoices.validateAmount
import za.co.smbi.dolirest.invoices.validatePaymentNumber
import za.co.smbi.dolirest.payments.PaymentDuplicate
import za.co.smbi.dolirest.payments.paymentAmount
import za.co.smbi.dolirest.payments.paymentCustomer
import za.co.smbi.dolirest.payments.paymentDate
import za.co.smbi.dolirest.payments.paymentNumber
import za.co.smbi.dolirest.payments.possiblePaymentDuplicates
import za.co.smbi.dolirest.payments.withPaymentRelations
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.collections.plusAssign
import androidx.core.content.edit

private fun rowsOf(data: Any): List<JSONObject> = when (data) {
    is JSONArray -> List(data.length()) { data.optJSONObject(it) }.filterNotNull()
    is JSONObject -> listOf(data)
    else -> emptyList()
}

private data class PendingPayment(
    val payload: JSONObject,
    val paymentDateMillis: Long,
    val dueDateMillis: Long,
    val paymentTypeId: String,
    val accountId: String,
    val saveDefaults: Boolean,
    val duplicates: List<PaymentDuplicate> = emptyList(),
)

/** Records a payment against [invoice], reporting any subsequent due-date update failure separately. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentForm(api: DolibarrApi, cache: OfflineCache, invoice: JSONObject, outstanding: Double, onClose: () -> Unit,
                onSaved: (String, Long, String?) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("payment_defaults", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var types by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var accounts by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var optionsError by remember { mutableStateOf<String?>(null) }

    var amount by remember { mutableStateOf("") }
    var typeText by remember { mutableStateOf("") }
    var accountText by remember { mutableStateOf("") }
    var saveDefaults by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf<Long?>(null) }
    var dueDate by remember { mutableStateOf<Long?>(null) }
    var dueDateEdited by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<String?>(null) }
    var number by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var duplicateConfirmation by remember { mutableStateOf<PendingPayment?>(null) }
    var lowAmountConfirmation by remember { mutableStateOf<PendingPayment?>(null) }
    var lowAmountConfirmed by remember { mutableStateOf(false) }
    var lowAmountLater by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val problems = mutableListOf<String>()
            types = cache.readRows("payment_types").orEmpty().filter { optionId(it) != null }
            accounts = cache.readRows("bankaccounts").orEmpty().filter { optionId(it) != null }
            runCatching {
                val fetched = rowsOf(api.get("setup/dictionary/payment_types")).filter { optionId(it) != null }
                cache.replaceRows("payment_types", fetched)
                types = fetched
            }
                .onFailure { problems += errorText(it as Exception) }
            runCatching {
                val fetched = rowsOf(api.get("bankaccounts")).filter { optionId(it) != null }
                cache.replaceRows("bankaccounts", fetched)
                accounts = fetched
            }
                .onFailure { problems += errorText(it as Exception) }
            optionsError = problems.firstOrNull()
            val defaultType = prefs.getString("type", null)
            val defaultAccount = prefs.getString("account", null)
            defaultOption(types, defaultType)?.let { typeText = optionLabel(it) }
            defaultOption(accounts, defaultAccount)?.let { accountText = optionLabel(it) }
        }
        loading = false
    }

    val type = types.firstOrNull { optionLabel(it).equals(typeText.trim(), true) }
    val account = accounts.firstOrNull { optionLabel(it).equals(accountText.trim(), true) }
    val dirty = amount.isNotBlank() || number.isNotBlank() || date != null

    fun close() {
        if (saving) return
        if (dirty) confirmDiscard = true else onClose()
    }
    BackHandler { close() }

    fun pendingRow(pending: PendingPayment): JSONObject = JSONObject()
        .put("invoice_id", invoice.optString("id"))
        .put("invoice_ref", invoice.optString("ref"))
        .put("customer_name", invoice.optString("thirdparty_name"))
        .put("socid", invoice.optString("socid"))
        .put("payment_date", pending.paymentDateMillis)
        .put("due_date", pending.dueDateMillis)
        .put(
            "amount",
            pending.payload.optJSONObject("arrayofamounts")
                ?.optJSONObject(invoice.optString("id"))
                ?.optString("amount")
                .orEmpty()
        )
        .put("number", pending.payload.optString("num_payment"))
        .put("type_id", pending.paymentTypeId)
        .put("type_label", optionLabel(type ?: JSONObject()))
        .put("account_id", pending.accountId)
        .put("account_label", optionLabel(account ?: JSONObject()))
        .put("payload", pending.payload.toString())

    fun saveForLater(pending: PendingPayment) {
        saving = true
        scope.launch {
            try {
                val row = withContext(Dispatchers.IO) {
                    if (pending.saveDefaults) prefs.edit {
                        putString("type", pending.paymentTypeId)
                        putString("account", pending.accountId)
                    }
                    pendingRow(pending)
                }
                cache.addPendingPayment(row)
                onClose()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
                saving = false
            }
        }
    }

    fun recordPayment(pending: PendingPayment) {
        saving = true
        error = null
        scope.launch {
            try {
                val dueError = withContext(Dispatchers.IO) {
                    if (pending.saveDefaults) prefs.edit {
                        putString("type", pending.paymentTypeId)
                        putString("account", pending.accountId)
                    }
                    capturePaymentAndUpdateDueDate(
                        invoice.optString("id"),
                        pending.payload,
                        pending.dueDateMillis,
                        api::send
                    )
                }
                if (dueError != null) Log.w("DolirestHttp", "Payment recorded, but invoice due date update failed.", dueError)
                onSaved(invoice.optString("id"), pending.paymentDateMillis, dueError?.let { errorText(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is IOException || (e is ApiException && (e.status == null || e.status!! >= 500))) {
                    val row = withContext(Dispatchers.IO) {
                        val saved = pendingRow(pending)
                        cache.addPendingPayment(saved)
                        saved
                    }
                    Log.w("DolirestHttp", "Payment saved for later after submission failure.", e)
                    onClose()
                } else {
                    error = errorText(e)
                    saving = false
                }
            }
        }
    }

    fun save(later: Boolean? = null) {
        submitted = true
        if (later != null) lowAmountLater = later
        if (saving || validateAmount(amount, outstanding) != null || type == null || account == null ||
            date == null || isFutureDate(date!!) || dueDate == null || validatePaymentNumber(number) != null) return
        val payload = try {
            paymentPayload(
                invoice.optString("id"),
                amount,
                SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(date!!)),
                optionId(type)!!,
                optionId(account)!!,
                number
            )
        } catch (e: ApiException) { error = e.message; return }
        val pending = PendingPayment(
            payload = payload,
            paymentDateMillis = date!!,
            dueDateMillis = dueDate!!,
            paymentTypeId = optionId(type)!!,
            accountId = optionId(account)!!,
            saveDefaults = saveDefaults,
        )
        if (amount.trim().toDouble() < 100.0 && !lowAmountConfirmed) {
            lowAmountConfirmation = pending
            return
        }
        lowAmountConfirmed = false
        if (lowAmountLater) {
            lowAmountLater = false
            saveForLater(pending)
            return
        }
        saving = true
        error = null
        scope.launch {
            try {
                val duplicates = withContext(Dispatchers.IO) {
                    SyncService.refreshPaymentMonth(api, cache, paymentMonthAt(pending.paymentDateMillis))
                    val payments = cache.readRows("paiements")
                        ?: throw ApiException("Saved payments are unavailable for duplicate checking.")
                    val clients = cache.readRows("thirdparties").orEmpty()
                    val invoices = cache.readRows("invoices").orEmpty()
                    possiblePaymentDuplicates(
                        withPaymentRelations(payments, clients, invoices),
                        invoice.optString("socid"),
                        pending.paymentDateMillis,
                        pending.payload.optString("num_payment"),
                    )
                }
                if (duplicates.isNotEmpty()) {
                    duplicateConfirmation = pending.copy(duplicates = duplicates)
                    saving = false
                } else recordPayment(pending)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is IOException || (e is ApiException && (e.status == null || e.status!! >= 500))) {
                    withContext(Dispatchers.IO) {
                        cache.addPendingPayment(pendingRow(pending))
                    }
                    Log.w("DolirestHttp", "Payment saved for later after duplicate check failure.", e)
                    onClose()
                } else {
                    error = "Could not check for duplicate payments. No payment was submitted. ${errorText(e)}"
                    saving = false
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Record Payment") },
                navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, contentDescription = "Close") } },
                actions = {
                    Button(onClick = ::save, enabled = !saving) {
                        if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        else Text("Submit payment")
                    }
                    Spacer(Modifier.width(12.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 700.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val customer = invoice.optString("thirdparty_name").trim()
                val reference = invoice.optString("ref").ifBlank { "Invoice ${invoice.optString("id")}" }
                FormField(Modifier,
                    if (customer.isEmpty()) reference else "$reference · $customer",
                    {},
                    "Invoice",
                    Icons.Outlined.Receipt,
                    readOnly = true
                )
                Text("Outstanding: ${
                    money(
                        outstanding
                    )
                }")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picker = "payment" }, modifier = Modifier.weight(1f), enabled = !saving,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Payment date")
                            Text(date?.let {
                                formatDate(
                                    it
                                )
                            } ?: "Select date", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedButton(onClick = { picker = "due" }, modifier = Modifier.weight(1f), enabled = !saving && date != null,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Due date")
                            Text(dueDate?.let {
                                formatDate(
                                    it
                                )
                            } ?: "Select date", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (submitted && date == null) Text("Select a payment date.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                if (submitted && date?.let { isFutureDate(it) } == true) Text("Payment date cannot be in the future.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (submitted && date != null && dueDate == null) Text("Select a due date.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                FormField(Modifier,
                    number,
                    { number = it.filter(Char::isDigit) },
                    "Payment number *",
                    Icons.Outlined.Numbers,
                    KeyboardType.Number,
                    ime = ImeAction.Next,
                    error = if (submitted) validatePaymentNumber(number) else null
                )
                FormField(Modifier,
                    amount,
                    { amount = it },
                    "Amount paid *",
                    Icons.Outlined.Payments,
                    KeyboardType.Decimal,
                    error = if (submitted) validateAmount(amount, outstanding) else null
                )
                SuggestField(
                    typeText, { typeText = it }, "Payment type *", Icons.Outlined.Category,
                    optionChoices(types, typeText),
                    hint = "Search payment type", showSimilar = false,
                    error = if (submitted && type == null) "Select a payment type." else null
                )
                SuggestField(
                    accountText,
                    { accountText = it },
                    "Bank account *",
                    Icons.Outlined.AccountBalance,
                    optionChoices(accounts, accountText),
                    hint = "Search bank account",
                    showSimilar = false,
                    helper = "Choose an account that accepts this payment type.",
                    error = if (submitted && account == null) "Select a bank account." else null
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(saveDefaults, { saveDefaults = it })
                    Text("Save payment type and bank account as defaults")
                }
                optionsError?.let { Text("Some choices could not be refreshed: $it", color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    if (picker != null) {
        val state = rememberDatePickerState(initialSelectedDateMillis = localToPicker(
            (if (picker == "payment") date else dueDate)
                ?: startOfToday()
        ),
            selectableDates = if (picker == "payment") PastAndPresentDates else object : SelectableDates {})
        DatePickerDialog(
            onDismissRequest = { picker = null },
            confirmButton = { TextButton(onClick = {
                state.selectedDateMillis?.let {
                    val selected = pickerToLocal(it)
                    if (picker == "payment") {
                        if (isFutureDate(selected)) error = "Payment date cannot be in the future."
                        else {
                            date = selected
                            if (!dueDateEdited) dueDate = nextMonthDueDate(selected)
                        }
                    } else {
                        dueDate = selected
                        dueDateEdited = true
                    }
                }
                picker = null
            }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { picker = null }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard changes?") },
        text = { Text("You have unsaved changes. Are you sure you want to cancel?") },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
    )

    lowAmountConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { lowAmountConfirmation = null; lowAmountLater = false },
            title = { Text("Confirm small payment") },
            text = { Text("The payment amount is less than 100. Do you want to continue?") },
            confirmButton = {
                TextButton(onClick = {
                    lowAmountConfirmation = null
                    lowAmountConfirmed = true
                    save()
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { lowAmountConfirmation = null; lowAmountLater = false }) { Text("Cancel") } },
        )
    }

    duplicateConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { duplicateConfirmation = null },
            title = { Text("Possible duplicate payment") },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Review the existing payment(s) before proceeding. Receipt numbers may be reused, so confirm this payment is correct.")
                    pending.duplicates.forEach { duplicate ->
                        val existing = duplicate.payment
                        HorizontalDivider()
                        Text("${paymentCustomer(existing)} · ${paymentDate(existing) ?: "Date unavailable"}",
                            style = MaterialTheme.typography.titleSmall)
                        Text("Payment number: ${paymentNumber(existing)} · Amount: ${paymentAmount(existing).ifEmpty { "Unavailable" }}")
                        existing.optString("invoice_ref").takeIf(String::isNotBlank)?.let { Text("Invoice: $it") }
                        duplicate.reasons.forEach { Text("Warning: $it", color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { duplicateConfirmation = null; recordPayment(pending) }) { Text("Confirm and submit") }
            },
            dismissButton = {
                TextButton(onClick = { duplicateConfirmation = null }) { Text("Cancel") }
            },
        )
    }
}
