package za.co.smbi.dolirest.invoices

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import za.co.smbi.dolirest.clients.FormField
import za.co.smbi.dolirest.clients.SuggestField
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.collections.plus

enum class InvoiceOutcome { Validated, DraftSaved, DraftNeedsRefresh }

private data class PendingInvoice(
    val payload: JSONObject,
    val duplicates: List<InvoiceDuplicate>,
)

private const val DAY = 24L * 60 * 60 * 1000

internal fun formatDate(millis: Long): String =
    SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(millis))

internal fun startOfToday(): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

/** The date picker works in UTC midnight; local noon keeps the calendar day stable. */
internal fun pickerToLocal(utcMillis: Long): Long {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMillis }
    return Calendar.getInstance().apply {
        clear(); set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), 12, 0, 0)
    }.timeInMillis
}

internal fun localToPicker(millis: Long): Long {
    val local = Calendar.getInstance().apply { timeInMillis = millis }
    return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear(); set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
}

internal object PastAndPresentDates : SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long): Boolean = !isFutureDate(
        pickerToLocal(utcTimeMillis)
    )
    override fun isSelectableYear(year: Int): Boolean = year <= Calendar.getInstance().get(Calendar.YEAR)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoiceForm(
    api: DolibarrApi, cache: OfflineCache, initialCustomer: JSONObject?,
    onClose: () -> Unit, onDone: (InvoiceOutcome) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var customers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var products by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var productsEnabled by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }

    var customer by remember { mutableStateOf(initialCustomer) }
    var customerText by remember { mutableStateOf(initialCustomer?.let(::customerLabel).orEmpty()) }
    var invoiceDate by remember { mutableLongStateOf(startOfToday()) }
    var dueDate by remember { mutableLongStateOf(startOfToday() + 30 * DAY) }
    var datePicker by remember { mutableStateOf<String?>(null) }
    var reference by remember { mutableStateOf("") }
    var nextKey by remember { mutableLongStateOf(1) }
    var lines by remember { mutableStateOf(listOf(
        InvoiceLineDraft(
            0
        )
    )) }
    var submitted by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var warehouses by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    var pendingInvoice by remember { mutableStateOf<String?>(null) }
    var duplicateConfirmation by remember { mutableStateOf<PendingInvoice?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            customers = eligibleCustomers(
                cache.readRows("thirdparties") ?: emptyList()
            )
            products = eligibleProducts(
                cache.readRows("products") ?: emptyList()
            )
            productsEnabled = (cache.readModules() ?: emptyList()).any { it == "product" || it == "products" }
        }
        loading = false
    }

    val dirty = customerText.isNotBlank() || reference.isNotBlank() ||
        lines.any { it.description.isNotBlank() || it.price.isNotBlank() }

    fun close() { if (dirty && !working) confirmDiscard = true else onClose() }
    BackHandler { close() }

    fun update(key: Long, change: (InvoiceLineDraft) -> InvoiceLineDraft) {
        lines = lines.map { if (it.key == key) change(it) else it }
    }

    suspend fun cacheInvoice(id: String) = withContext(Dispatchers.IO) {
        runCatching { SyncService.refreshClientInvoices(api, cache, customer?.optString("id").orEmpty(), id) }
    }

    fun validate(id: String, warehouseId: Int) {
        working = true
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    api.send("POST", "invoices/$id/validate", JSONObject().put("idwarehouse", warehouseId).put("notrigger", 0))
                }
                InvoiceOutcome.Validated
            } catch (e: Exception) {
                error = "The draft was saved, but could not be validated. ${
                    _root_ide_package_.za.co.smbi.dolirest.errorText(
                        e
                    )
                }"
                InvoiceOutcome.DraftSaved
            }
            cacheInvoice(id)
            working = false
            pendingInvoice = null
            warehouses = null
            onDone(outcome)
        }
    }

    fun createInvoice(payload: JSONObject) {
        working = true
        error = null
        scope.launch {
            try {
                val id = withContext(Dispatchers.IO) {
                    recordIdFromResponse(
                        api.send("POST", "invoices", payload)
                    )
                }
                if (id == null) { working = false; onDone(InvoiceOutcome.DraftNeedsRefresh); return@launch }
                cacheInvoice(id)
                if (!needsWarehouse(payload)) { validate(id, 0); return@launch }
                val list = withContext(Dispatchers.IO) {
                    warehouseLabels(runCatching {
                        val rows = mutableListOf<JSONObject>()
                        api.forEachPage("warehouses") { page ->
                            for (i in 0 until page.length()) rows.add(
                                page.getJSONObject(i)
                            )
                        }
                        rows.toList()
                    }.getOrNull() ?: cache.readRows("warehouses") ?: emptyList())
                }
                val preferred = preferredWarehouse(lines)
                    ?.takeIf { p -> list.isEmpty() || list.any { it.first == p } }
                when {
                    preferred != null -> validate(id, preferred)
                    list.size == 1 -> validate(id, list.first().first)
                    list.isEmpty() -> validate(id, 0)
                    else -> { pendingInvoice = id; warehouses = list; working = false }
                }
            } catch (e: Exception) {
                error = if (e is java.io.IOException) "Could not reach Dolibarr. Check your internet connection and try again."
                else _root_ide_package_.za.co.smbi.dolirest.errorText(e)
                working = false
            }
        }
    }

    fun submit() {
        submitted = true
        val selected = customer
        if (working || selected == null || isFutureDate(invoiceDate) || dueDate < invoiceDate || lines.any(::lineErrors)) return
        val payload = try {
            invoiceDraftPayload(
                selected.optString("id"),
                invoiceDate,
                dueDate,
                reference,
                lines.map(::invoiceLinePayload)
            )
        } catch (e: ApiException) { error = e.message; return }
        val customerId = selected.optString("id")
        val duplicateCheckTime = System.currentTimeMillis()
        val lineArray = payload.optJSONArray("lines") ?: JSONArray()
        val proposedLines = List(lineArray.length()) { lineArray.getJSONObject(it) }
        working = true
        error = null
        scope.launch {
            try {
                val duplicates = withContext(Dispatchers.IO) {
                    SyncService.refreshClientInvoices(api, cache, customerId, "")
                    val invoices = cache.readRows("invoices")
                        ?: throw ApiException("Saved invoices are unavailable for duplicate checking.")
                    val candidates = invoicesForDuplicateCheck(invoices, customerId, duplicateCheckTime)
                    val existingLines = candidates.associate { existing ->
                        val id = existing.optString("id")
                        if (id.toLongOrNull()?.let { it > 0 } != true) {
                            throw ApiException("An existing invoice has no valid ID for duplicate checking.")
                        }
                        val live = SyncService.refreshInvoice(api, cache, id)
                        val array = live.optJSONArray("lines")
                            ?: throw ApiException("Dolibarr did not return lines for invoice ${existing.optString("ref")}.")
                        val linesForInvoice = List(array.length()) { array.getJSONObject(it) }
                        id to linesForInvoice
                    }
                    findInvoiceDuplicates(
                        invoices, customerId, duplicateCheckTime, proposedLines, existingLines,
                        payload.optString("ref_customer"),
                    )
                }
                if (duplicates.isNotEmpty()) {
                    duplicateConfirmation = PendingInvoice(payload, duplicates)
                    working = false
                } else createInvoice(payload)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = if (e is java.io.IOException) "Could not check for duplicate invoices while offline. No invoice was created."
                    else "Could not check for duplicate invoices. No invoice was created. ${_root_ide_package_.za.co.smbi.dolirest.errorText(e)}"
                working = false
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("New Invoice") },
                navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, contentDescription = "Close") } },
                actions = {
                    Button(onClick = ::submit, enabled = !working) {
                        Icon(Icons.Outlined.CheckCircle, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Create & validate")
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
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val labels = customers.map(::customerLabel)
                SuggestField(
                    customerText,
                    { text ->
                        customerText = text
                        if (customer != null && customerLabel(customer!!) != text) customer = null
                    },
                    "Search customers *", Icons.Outlined.Person,
                    labels.filter {
                        customerText.isBlank() || it.contains(
                            customerText.trim(),
                            true
                        )
                    }.take(50),
                    error = if (submitted && customer == null) "Choose a customer from the list." else null,
                    onPick = { picked ->
                        customerText = picked
                        customer = customers.firstOrNull { customerLabel(it) == picked }
                    },
                    showSimilar = false,
                    helper = if (loading) "Loading customers..." else if (customers.isEmpty()) "No cached customers. Sync to load customers." else null,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { datePicker = "invoice" },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Invoice date")
                            Text(formatDate(invoiceDate), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedButton(
                        onClick = { datePicker = "due" },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Due date")
                            Text(formatDate(dueDate), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (submitted && isFutureDate(invoiceDate)) {
                    Text("Invoice date cannot be in the future.", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                FormField(Modifier,
                    reference,
                    { reference = it },
                    "Customer reference (optional)",
                    Icons.Outlined.Tag
                )

                Text("Invoice lines", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (loading.not() && products.isEmpty()) Text(
                    if (productsEnabled) "No saved products are available. Enter a free-text line below."
                    else "The product catalogue is not enabled. You can still add a free-text line.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                lines.forEachIndexed { index, line ->
                    key(line.key) {
                        InvoiceLineEditor(index, line, products, submitted, lines.size > 1,
                            onChange = { change -> update(line.key, change) },
                            onRemove = { lines = lines.filter { it.key != line.key } })
                    }
                }
                OutlinedButton({ lines = lines + InvoiceLineDraft(
                    nextKey++
                )
                }, Modifier.align(Alignment.Start)) {
                    Icon(Icons.Outlined.Add, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add another line")
                }
                Text("Estimated total including tax: ${
                    money(
                        estimatedTotal(lines)
                    )
                }", Modifier.fillMaxWidth(),
                    textAlign = TextAlign.End, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    datePicker?.let { which ->
        val state = rememberDatePickerState(
            initialSelectedDateMillis = localToPicker(if (which == "invoice") invoiceDate else dueDate),
            selectableDates = if (which == "invoice") PastAndPresentDates else object : SelectableDates {},
        )
        DatePickerDialog(
            onDismissRequest = { datePicker = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { picked ->
                        val local = pickerToLocal(picked)
                        if (which == "invoice") {
                            if (isFutureDate(local)) error = "Invoice date cannot be in the future."
                            else { invoiceDate = local; if (dueDate < local) dueDate = local }
                        } else dueDate = maxOf(local, invoiceDate)
                    }
                    datePicker = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { datePicker = null }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }

    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text("Discard changes?") },
        text = { Text("You have unsaved changes. Are you sure you want to cancel?") },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
    )

    duplicateConfirmation?.let { pending ->
        AlertDialog(
            onDismissRequest = { duplicateConfirmation = null },
            title = { Text("Possible duplicate invoice") },
            text = {
                Column(
                    Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Review the existing invoice(s) before proceeding. Confirm that this new invoice is correct.")
                    pending.duplicates.forEach { duplicate ->
                        val existing = duplicate.invoice
                        HorizontalDivider()
                        Text(existing.optString("ref").ifBlank { "Invoice ${existing.optString("id")}" },
                            style = MaterialTheme.typography.titleSmall)
                        invoiceDuplicateDateMillis(existing)?.let { Text("Date: ${formatDate(it)}") }
                        Text("Customer: ${existing.optString("thirdparty_name").ifBlank { customerLabel(customer!!) }}")
                        Text("Total: ${money(invoiceTotalValue(existing))}")
                        duplicate.reasons.forEach { Text("Warning: $it", color = MaterialTheme.colorScheme.error) }
                        duplicate.lines.take(3).forEach { line -> Text("- ${invoiceLineView(line).title}") }
                        if (duplicate.lines.size > 3) Text("...and ${duplicate.lines.size - 3} more lines")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val payload = pending.payload
                    duplicateConfirmation = null
                    createInvoice(payload)
                }) { Text("Confirm and create") }
            },
            dismissButton = { TextButton(onClick = { duplicateConfirmation = null }) { Text("Cancel") } },
        )
    }

    warehouses?.let { list ->
        var text by remember { mutableStateOf("") }
        var chosen by remember { mutableStateOf<Int?>(null) }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Select warehouse for validation") },
            text = {
                SuggestField(
                    text,
                    { text = it; chosen = null },
                    "Warehouse",
                    Icons.Outlined.Warehouse,
                    list.map { it.second }
                        .filter { text.isBlank() || it.contains(text.trim(), true) },
                    showSimilar = false,
                    onPick = { picked ->
                        text = picked; chosen = list.firstOrNull { it.second == picked }?.first
                    })
            },
            confirmButton = {
                TextButton(enabled = chosen != null, onClick = { validate(pendingInvoice!!, chosen!!) }) { Text("Validate invoice") }
            },
            dismissButton = {
                TextButton(onClick = { val id = pendingInvoice; warehouses = null; pendingInvoice = null; if (id != null) onDone(InvoiceOutcome.DraftSaved) }) {
                    Text("Keep as draft")
                }
            },
        )
    }

    if (working) Dialog(onDismissRequest = {}) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                Text("Creating and validating invoice...")
            }
        }
    }
}

@Composable
internal fun InvoiceLineEditor(
    index: Int, line: InvoiceLineDraft, products: List<JSONObject>, submitted: Boolean, removable: Boolean,
    onChange: ((InvoiceLineDraft) -> InvoiceLineDraft) -> Unit, onRemove: () -> Unit,
) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Line ${index + 1}", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                if (removable) IconButton(onClick = onRemove) { Icon(Icons.Outlined.Delete, contentDescription = "Remove line") }
            }
            if (products.isNotEmpty()) {
                val labels = products.map(::productLabel)
                SuggestField(
                    line.productText,
                    { text ->
                        onChange {
                            it.copy(
                                productText = text,
                                product = if (it.product != null && productLabel(it.product) != text) null else it.product
                            )
                        }
                    },
                    "Search saved products (optional)", Icons.Outlined.Inventory2,
                    labels.filter {
                        line.productText.isBlank() || it.contains(
                            line.productText.trim(),
                            true
                        )
                    }.take(30),
                    showSimilar = false,
                    onPick = { picked ->
                        products.firstOrNull { productLabel(it) == picked }
                            ?.let { p -> onChange {
                                applyProduct(
                                    it,
                                    p
                                )
                            } }
                    },
                )
            }
            FormField(Modifier,
                line.description,
                { text -> onChange { it.copy(description = text) } },
                "Description *",
                null,
                error = if (submitted) validateDescription(
                    line.description
                ) else null
            )
            if (line.product == null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Item type:")
                FilterChip(line.type == 1, { onChange { it.copy(type = 1) } }, { Text("Service") })
                FilterChip(line.type == 0, { onChange { it.copy(type = 0) } }, { Text("Product") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                FormField(
                    modifier = Modifier.weight(1f),
                    line.quantity,
                    { text -> onChange { it.copy(quantity = text) } },
                    "Quantity *",
                    null,
                    KeyboardType.Decimal,
                    error = if (submitted) validateQuantity(
                        line.quantity
                    ) else null,

                )
                FormField(
                    modifier = Modifier.weight(1.4f),
                    line.price,
                    { text -> onChange { it.copy(price = text) } },
                    "Unit price *",
                    null,
                    KeyboardType.Decimal,
                    error = if (submitted) validatePrice(line.price) else null
                )
                FormField(
                    modifier = Modifier.weight(1f),
                    line.tax,
                    { text -> onChange { it.copy(tax = text) } },
                    "Tax % *",
                    null,
                    KeyboardType.Decimal,
                    ime = ImeAction.Done,
                    error = if (submitted) validateTax(line.tax) else null
                )
            }
        }
    }
}
