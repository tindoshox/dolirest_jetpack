package za.co.smbi.dolirest.quotations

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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.clients.FormField
import za.co.smbi.dolirest.clients.SuggestField
import za.co.smbi.dolirest.errorText
import za.co.smbi.dolirest.invoices.InvoiceLineDraft
import za.co.smbi.dolirest.invoices.InvoiceLineEditor
import za.co.smbi.dolirest.invoices.customerLabel
import za.co.smbi.dolirest.invoices.eligibleCustomers
import za.co.smbi.dolirest.invoices.eligibleProducts
import za.co.smbi.dolirest.invoices.estimatedTotal
import za.co.smbi.dolirest.invoices.formatDate
import za.co.smbi.dolirest.invoices.invoiceLinePayload
import za.co.smbi.dolirest.invoices.lineErrors
import za.co.smbi.dolirest.invoices.localToPicker
import za.co.smbi.dolirest.invoices.money
import za.co.smbi.dolirest.invoices.pickerToLocal
import za.co.smbi.dolirest.invoices.recordIdFromResponse
import za.co.smbi.dolirest.invoices.startOfToday
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import java.io.IOException

private const val DAY = 24L * 60 * 60 * 1000

/** [onDone] gets true when Dolibarr returned the new quotation's id. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuotationForm(api: DolibarrApi, cache: OfflineCache, onClose: () -> Unit, onDone: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var customers by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var products by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var productsEnabled by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var customer by remember { mutableStateOf<JSONObject?>(null) }
    var customerText by remember { mutableStateOf("") }
    var date by remember { mutableLongStateOf(startOfToday()) }
    var validUntil by remember { mutableLongStateOf(startOfToday() + 30 * DAY) }
    var datePicker by remember { mutableStateOf<String?>(null) }
    var reference by remember { mutableStateOf("") }
    var nextKey by remember { mutableLongStateOf(1) }
    var lines by remember { mutableStateOf(listOf(InvoiceLineDraft(0))) }
    var submitted by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            customers = eligibleCustomers(cache.readRows("thirdparties") ?: emptyList())
            products = eligibleProducts(cache.readRows("products") ?: emptyList())
            productsEnabled = (cache.readModules() ?: emptyList()).any { it == "product" || it == "products" }
        }
        loading = false
    }

    val dirty = customerText.isNotBlank() || reference.isNotBlank() || lines.any { it.description.isNotBlank() || it.price.isNotBlank() }
    fun close() { if (dirty && !working) confirmDiscard = true else onClose() }
    BackHandler { close() }

    fun update(key: Long, change: (InvoiceLineDraft) -> InvoiceLineDraft) {
        lines = lines.map { if (it.key == key) change(it) else it }
    }

    fun submit() {
        submitted = true
        val selected = customer
        if (working || selected == null || validUntil < date || lines.any(::lineErrors)) return
        val payload = try {
            quotationDraftPayload(
                selected.optString("id"), date, validUntil, reference, lines.map(
                    ::invoiceLinePayload
                )
            )
        } catch (e: ApiException) { error = e.message; return }
        working = true
        error = null
        scope.launch {
            try {
                val id = withContext(Dispatchers.IO) {
                    recordIdFromResponse(
                        api.send(
                            "POST",
                            "proposals",
                            payload
                        )
                    )
                }
                if (id != null) withContext(Dispatchers.IO) {
                    runCatching { SyncService.refreshClientQuotations(api, cache, selected.optString("id"), id) }
                }
                working = false
                onDone(id != null)
            } catch (e: Exception) {
                error = if (e is IOException) "Could not reach Dolibarr. Check your internet connection and try again." else errorText(
                    e
                )
                working = false
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("New Quotation") },
                navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, contentDescription = "Close") } },
                actions = {
                    Button(onClick = ::submit, enabled = !working) { Text("Create Draft") }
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
                    "Customer *", Icons.Outlined.Person,
                    labels.filter {
                        customerText.isBlank() || it.contains(
                            customerText.trim(),
                            true
                        )
                    }.take(50),
                    hint = "Search customer name",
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
                        onClick = { datePicker = "date" },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Quotation date")
                            Text(formatDate(date), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedButton(
                        onClick = { datePicker = "valid" },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Valid until")
                            Text(formatDate(validUntil), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                FormField(Modifier,
                    reference,
                    { reference = it },
                    "Customer PO / Reference (optional)",
                    Icons.Outlined.Tag
                )

                Text("Line items", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (!loading && products.isEmpty()) Text(
                    if (productsEnabled) "No saved products are available. Enter a free-text line below."
                    else "The product catalogue is not enabled. You can still add a free-text line.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                lines.forEachIndexed { index, line ->
                    key(line.key) {
                        InvoiceLineEditor(
                            index, line, products, submitted, lines.size > 1,
                            onChange = { change -> update(line.key, change) },
                            onRemove = { lines = lines.filter { it.key != line.key } })
                    }
                }
                OutlinedButton({ lines = lines + InvoiceLineDraft(nextKey++) }, Modifier.align(Alignment.Start)) {
                    Icon(Icons.Outlined.Add, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add item")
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
        val state = rememberDatePickerState(initialSelectedDateMillis = localToPicker(
            if (which == "date") date else validUntil
        )
        )
        DatePickerDialog(
            onDismissRequest = { datePicker = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { picked ->
                        val local =
                            pickerToLocal(picked)
                        if (which == "date") { date = local; if (validUntil < local) validUntil = local }
                        else validUntil = maxOf(local, date)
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

    if (working) Dialog(onDismissRequest = {}) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                Text("Creating quotation draft...")
            }
        }
    }
}
