package za.co.smbi.dolirest.payments

import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import za.co.smbi.dolirest.settings.applyCase
import za.co.smbi.dolirest.errorText
import za.co.smbi.dolirest.invoices.PayableInvoice
import za.co.smbi.dolirest.invoices.money
import za.co.smbi.dolirest.invoices.payableInvoices
import za.co.smbi.dolirest.invoices.withCustomerNames
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaymentList(
    cache: OfflineCache,
    api: DolibarrApi,
    refresh: Int,
    syncing: Boolean,
    onAddPayment: (JSONObject, Double) -> Unit,
    onRefresh: (PaymentMonth) -> Unit,
    onOpenPending: () -> Unit,
) {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var invoices by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var payments by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var pendingPayments by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var showInvoicePicker by remember { mutableStateOf(false) }
    val months = remember { lastPaymentMonths() }
    var month by rememberSaveable { mutableStateOf(months.first().let { "${it.year}-${it.month}" }) }
    val selectedMonth = remember(month) {
        val parts = month.split("-")
        PaymentMonth(parts[0].toInt(), parts[1].toInt())
    }
    var expanded by remember { mutableStateOf(false) }
    var monthComplete by remember(selectedMonth) { mutableStateOf(false) }
    var monthLoading by remember(selectedMonth) { mutableStateOf(true) }
    var monthError by remember(selectedMonth) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var monthRefresh by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    LaunchedEffect(cache, api, selectedMonth, retry, syncing) {
        monthLoading = true
        monthError = null
        try {
            if (!withContext(Dispatchers.IO) { cache.hasPaymentMonth(selectedMonth) }) {
                if (syncing) return@LaunchedEffect
                withContext(Dispatchers.IO) { SyncService.refreshPaymentMonth(api, cache, selectedMonth) }
            }
            monthComplete = true
            monthRefresh++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DolirestHttp", "Could not load payments for ${
                paymentMonthLabel(
                    selectedMonth
                )
            }.", e)
            monthError = "Could not load all payments for this month. Showing saved data. ${
                errorText(
                    e
                )
            }"
        } finally {
            if (!syncing || cache.hasPaymentMonth(selectedMonth)) monthLoading = false
        }
    }
    LaunchedEffect(cache, refresh, monthRefresh) {
        val data = withContext(Dispatchers.IO) {
            val cachedPayments = cache.readRows("paiements") ?: emptyList()
            val cachedInvoices = cache.readRows("invoices") ?: emptyList()
            Triple(
                withPaymentRelations(
                    cachedPayments,
                    cache.readRows("thirdparties") ?: emptyList(),
                    cachedInvoices,
                ),
                withCustomerNames(
                    cachedInvoices,
                    cache.readRows("thirdparties") ?: emptyList()
                ),
                cachedPayments,
            )
        }
        rows = data.first
        invoices = data.second
        payments = data.third
        pendingPayments = withContext(Dispatchers.IO) { cache.readPendingPayments() }
        if (cache.hasPaymentMonth(selectedMonth)) {
            monthComplete = true
            monthError = null
        }
        loading = false
    }
    val visible = remember(rows, selectedMonth) { paymentsInMonth(rows, selectedMonth) }
    val payable = remember(invoices, payments) {
        payableInvoices(
            invoices,
            payments,
            pendingPayments,
        )
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ExposedDropdownMenuBox(expanded, { expanded = it }, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)) {
                OutlinedTextField(
                    paymentMonthLabel(selectedMonth), {}, Modifier.fillMaxWidth().menuAnchor(
                        ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                    readOnly = true, singleLine = true, label = { Text("Payment month") },
                    leadingIcon = { Icon(Icons.Outlined.CalendarMonth, contentDescription = null) },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                )
                ExposedDropdownMenu(expanded, { expanded = false }) {
                    months.forEach { option ->
                        DropdownMenuItem(text = { Text(paymentMonthLabel(option)) }, onClick = {
                            month = "${option.year}-${option.month}"; expanded = false
                        })
                    }
                }
            }
            TextButton(onClick = onOpenPending, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("View payments saved for later")
            }

            monthError?.let { message ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { retry++ }) { Text("Retry") }
                }
            }
            if (!loading && monthComplete) Card(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                ListItem(
                    leadingContent = { Icon(Icons.Outlined.Payments, contentDescription = null) },
                    headlineContent = { Text("Total payments · ${paymentMonthLabel(selectedMonth)}") },
                    trailingContent = {
                        Text(String.format(Locale.US, "%.2f", totalPaymentAmount(visible)),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
            PullToRefreshBox(isRefreshing = syncing || monthLoading, onRefresh = { onRefresh(selectedMonth) }, modifier = Modifier.fillMaxSize()) {
                when {
                    loading || monthLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    visible.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.Payments, contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(if (monthComplete) "No payments in ${paymentMonthLabel(selectedMonth)}" else "No saved payments for this month", fontWeight = FontWeight.Bold)
                        if (monthComplete) Text("Payments from ${paymentMonthLabel(selectedMonth)} will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                        items(visible, key = { it.optString("id").ifEmpty { it.hashCode().toString() } }) { row ->
                            PaymentCard(row)
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { if (!loading && !syncing) showInvoicePicker = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text("Record payment") },
            expanded = true,
        )
    }

    if (showInvoicePicker) InvoicePaymentPicker(
        invoices = payable,
        onDismiss = { showInvoicePicker = false },
        onSelect = { option ->
            showInvoicePicker = false
            onAddPayment(option.invoice, option.outstanding)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingPayments(cache: OfflineCache, refresh: Int, onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var deleting by remember { mutableStateOf<JSONObject?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(cache, refresh) {
        rows = withContext(Dispatchers.IO) { cache.readPendingPayments() }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Payments saved for later") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Rounded.Close, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        if (rows.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No payments are waiting for submission.")
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { it.optString("id") }) { row ->
                    Card(Modifier.fillMaxWidth()) {
                        ListItem(
                            headlineContent = {
                                Text(row.optString("invoice_ref").ifBlank { "Invoice ${row.optString("invoice_id")}" })
                            },
                            supportingContent = {
                                Text("${row.optString("customer_name").ifBlank { "Customer unavailable" }} · ${row.optString("amount")}")
                            },
                            trailingContent = {
                                Row {
                                    TextButton(onClick = { editing = row }) { Text("Edit") }
                                    IconButton(onClick = { deleting = row }) {
                                        Icon(Icons.Outlined.Delete, contentDescription = "Delete")
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
    editing?.let { row ->
        var amount by remember(row) { mutableStateOf(row.optString("amount")) }
        var number by remember(row) { mutableStateOf(row.optString("number")) }
        var error by remember(row) { mutableStateOf<String?>(null) }
        var lowConfirm by remember(row) { mutableStateOf(false) }
        fun saveEdit() {
            val updated = JSONObject(row.toString()).put("amount", amount).put("number", number)
            updated.put("payload", JSONObject(row.optString("payload"))
                .put("amount", amount).put("num_payment", number).toString())
            rows = rows.map { if (it.optString("id") == updated.optString("id")) updated else it }
            cache.upsertRow("pending_payments", updated)
            editing = null
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit saved payment") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(amount, { amount = it }, label = { Text("Amount") }, singleLine = true)
                    OutlinedTextField(number, { number = it.filter(Char::isDigit) }, label = { Text("Payment number") }, singleLine = true)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = amount.toDoubleOrNull()
                    if (value == null || !value.isFinite() || value <= 0.0) {
                        error = "Enter an amount greater than zero."
                    } else if (value < 100.0) {
                        lowConfirm = true
                    } else {
                        saveEdit()
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
        if (lowConfirm) AlertDialog(
            onDismissRequest = { lowConfirm = false },
            title = { Text("Confirm small payment") },
            text = { Text("The payment amount is less than 100. Do you want to continue?") },
            confirmButton = {
                TextButton(onClick = {
                    lowConfirm = false
                    saveEdit()
                }) { Text("Confirm") }
            },
            dismissButton = { TextButton(onClick = { lowConfirm = false }) { Text("Cancel") } },
        )
    }
    deleting?.let { row ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete saved payment?") },
            text = { Text("This payment will be removed and will not be submitted.") },
            confirmButton = {
                TextButton(onClick = {
                    cache.deleteRow("pending_payments", row.optString("id"))
                    rows = rows.filterNot { it.optString("id") == row.optString("id") }
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun InvoicePaymentPicker(
    invoices: List<PayableInvoice>,
    onDismiss: () -> Unit,
    onSelect: (PayableInvoice) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val query = search.trim().lowercase()
    val filtered = remember(invoices, query) {
        invoices.filter { option ->
            option.invoice.optString("ref").lowercase().contains(query) ||
                option.invoice.optString("thirdparty_name").lowercase().contains(query) ||
                option.invoice.optString("socid").lowercase().contains(query)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select an invoice") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = applyCase(it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Search invoices") },
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Text(
                        if (invoices.isEmpty()) "No open invoices with an outstanding balance."
                        else "No invoices match your search.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(filtered, key = { it.invoice.optString("id") }) { option ->
                            TextButton(
                                onClick = { onSelect(option) },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        "${option.invoice.optString("ref").ifBlank { "Invoice ${option.invoice.optString("id")}" }} · ${
                                            money(
                                                option.outstanding
                                            )
                                        }",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        option.invoice.optString("thirdparty_name").ifBlank { "Client ${option.invoice.optString("socid")}" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PaymentCard(row: JSONObject) {
    val bold = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(paymentDate(row) ?: "—", style = bold, maxLines = 1)
                Spacer(Modifier.width(8.dp))
                Text(paymentType(row), Modifier.weight(1f), style = bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(paymentNumber(row), Modifier.weight(1f), style = bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(
                    paymentAmount(row), maxLines = 1, textAlign = TextAlign.End,
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val address = paymentCustomerAddress(row)
                if (address.isNotEmpty()) {
                    Text(
                        paymentCustomer(row), modifier = Modifier.weight(1f, fill = false),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(address, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else Text(
                    paymentCustomer(row), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
