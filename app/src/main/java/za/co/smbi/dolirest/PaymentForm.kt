package za.co.smbi.dolirest

import android.content.Context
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun rowsOf(data: Any): List<JSONObject> = when (data) {
    is JSONArray -> List(data.length()) { data.optJSONObject(it) }.filterNotNull()
    is JSONObject -> listOf(data)
    else -> emptyList()
}

/** Records a payment against [invoice]. [onSaved] gets the invoice id once Dolibarr accepted it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentForm(api: DolibarrApi, invoice: JSONObject, outstanding: Double, onClose: () -> Unit, onSaved: (String) -> Unit) {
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
    var showPicker by remember { mutableStateOf(false) }
    var number by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val problems = mutableListOf<String>()
            runCatching { types = rowsOf(api.get("setup/dictionary/payment_types")).filter { optionId(it) != null } }
                .onFailure { problems += errorText(it as Exception) }
            runCatching { accounts = rowsOf(api.get("bankaccounts")).filter { optionId(it) != null } }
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

    fun close() { if (dirty && !saving) confirmDiscard = true else onClose() }
    BackHandler { close() }

    fun save() {
        submitted = true
        if (saving || validateAmount(amount, outstanding) != null || type == null || account == null ||
            date == null || validatePaymentNumber(number) != null) return
        val payload = try {
            paymentPayload(invoice.optString("id"), amount, SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(date!!)),
                optionId(type)!!, optionId(account)!!, number)
        } catch (e: ApiException) { error = e.message; return }
        saving = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (saveDefaults) prefs.edit().putString("type", optionId(type)).putString("account", optionId(account)).apply()
                    api.send("POST", "invoices/paymentsdistributed", payload)
                }
                onSaved(invoice.optString("id"))
            } catch (e: Exception) {
                error = if (e is java.io.IOException) "Could not reach Dolibarr. Check your internet connection and try again." else errorText(e)
                saving = false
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
                FormField(if (customer.isEmpty()) reference else "$reference · $customer", {}, "Invoice", Icons.Outlined.Receipt, readOnly = true)
                Text("Outstanding: ${money(outstanding)}")
                FormField(amount, { amount = it }, "Amount paid *", Icons.Outlined.Payments, KeyboardType.Decimal,
                    error = if (submitted) validateAmount(amount, outstanding) else null)
                SuggestField(typeText, { typeText = it }, "Payment type *", Icons.Outlined.Category,
                    optionChoices(types, typeText),
                    hint = "Search payment type", showSimilar = false,
                    error = if (submitted && type == null) "Select a payment type." else null)
                SuggestField(accountText, { accountText = it }, "Bank account *", Icons.Outlined.AccountBalance,
                    optionChoices(accounts, accountText),
                    hint = "Search bank account", showSimilar = false,
                    helper = "Choose an account that accepts this payment type.",
                    error = if (submitted && account == null) "Select a bank account." else null)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(saveDefaults, { saveDefaults = it })
                    Text("Save payment type and bank account as defaults")
                }
                OutlinedButton({ showPicker = true }, enabled = !saving) {
                    Icon(Icons.Outlined.CalendarMonth, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(date?.let { "Payment date: " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it)) } ?: "Select payment date")
                }
                if (submitted && date == null) Text("Select a payment date.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                FormField(number, { number = it.filter(Char::isDigit) }, "Payment number *", Icons.Outlined.Numbers, KeyboardType.Number,
                    ime = ImeAction.Done, error = if (submitted) validatePaymentNumber(number) else null)
                optionsError?.let { Text("Some choices could not be refreshed: $it", color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    if (showPicker) {
        val state = rememberDatePickerState(initialSelectedDateMillis = localToPicker(date ?: startOfToday()))
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = { TextButton(onClick = { state.selectedDateMillis?.let { date = pickerToLocal(it) }; showPicker = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard changes?") },
        text = { Text("You have unsaved changes. Are you sure you want to cancel?") },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
    )
}
