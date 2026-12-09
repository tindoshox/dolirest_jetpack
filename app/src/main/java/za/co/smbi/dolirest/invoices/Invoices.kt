package za.co.smbi.dolirest.invoices

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.StatusBadge
import za.co.smbi.dolirest.workspace.SyncService
import za.co.smbi.dolirest.settings.applyCase
import za.co.smbi.dolirest.dashboard.invoiceStatus
import za.co.smbi.dolirest.dashboard.isCreditNote
import za.co.smbi.dolirest.clients.isSupplier

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InvoiceList(cache: OfflineCache, api: DolibarrApi, showProduct: Boolean, refresh: Int, syncing: Boolean,
                onRefresh: () -> Unit, onAdd: () -> Unit, onMessage: (String) -> Unit, onOpen: (JSONObject) -> Unit) {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var suppliersExist by remember { mutableStateOf(false) }
    var supplierInvoices by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(InvoiceFilter.Open) }
    var sort by rememberSaveable { mutableStateOf(InvoiceSort.DueDate) }
    var sortAscending by rememberSaveable { mutableStateOf(true) }
    var dueDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDuePicker by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var lineErrorReported by remember(refresh) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(cache, refresh, supplierInvoices) {
        rows = withContext(Dispatchers.IO) {
            val clients = cache.readRows("thirdparties") ?: emptyList()
            suppliersExist = clients.any(::isSupplier)
            val source = if (supplierInvoices) "supplierinvoices" else "invoices"
            withCustomerNames(cache.readRows(source) ?: emptyList(), clients)
                .filterNot(::isCreditNote)
        }
        loading = false
    }
    val visible = remember(rows, search, filter, dueDate, sort, sortAscending) {
        filterInvoices(
            rows,
            search,
            filter,
            dueDate,
            sort,
            sortAscending,
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp
        Column(Modifier.fillMaxSize()) {
            val searchField: @Composable (Modifier) -> Unit = { m ->
                OutlinedTextField(search, { search = applyCase(it) }, m, singleLine = true,
                    placeholder = { Text("#, name, address, town, phone") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (search.isNotEmpty()) IconButton(onClick = { search = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
            }
            val selector: @Composable (Modifier) -> Unit = { m ->
                SingleChoiceSegmentedButtonRow(m) {
                    InvoiceFilter.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = filter == option, onClick = { filter = option },
                            shape = SegmentedButtonDefaults.itemShape(index, InvoiceFilter.entries.size),
                        ) { Text(option.label, maxLines = 1) }
                    }
                }
            }
            if (wide) Row(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                searchField(Modifier.weight(1f)); selector(Modifier.width(380.dp))
            } else Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                searchField(Modifier.fillMaxWidth()); selector(Modifier.fillMaxWidth())
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (suppliersExist) {
                    SingleChoiceSegmentedButtonRow {
                        SegmentedButton(
                            selected = !supplierInvoices,
                            onClick = { supplierInvoices = false },
                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                        ) { Text("Customer") }
                        SegmentedButton(
                            selected = supplierInvoices,
                            onClick = { supplierInvoices = true },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                        ) { Text("Supplier") }
                    }
                }
                if (filter == InvoiceFilter.Open) {
                    OutlinedButton(onClick = { showDuePicker = true }) {
                        Text(dueDate?.let { "Due: ${formatDate(it)}" } ?: "Filter by due date")
                    }
                    if (dueDate != null) {
                        TextButton(onClick = { dueDate = null }) { Text("Clear") }
                    }
                }
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { showSortMenu = true },
                            shape = RoundedCornerShape(
                                topStart = 50.dp,
                                bottomStart = 50.dp,
                                topEnd = 0.dp,
                                bottomEnd = 0.dp,
                            ),
                            contentPadding = PaddingValues(start = 12.dp, end = 8.dp),
                        ) {
                            Text("Sort: ${sort.label}", maxLines = 1)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, Modifier.size(18.dp))
                        }
                        OutlinedButton(
                            onClick = { sortAscending = !sortAscending },
                            modifier = Modifier.offset(x = (-1).dp).width(48.dp),
                            shape = RoundedCornerShape(
                                topStart = 0.dp,
                                bottomStart = 0.dp,
                                topEnd = 50.dp,
                                bottomEnd = 50.dp,
                            ),
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Icon(
                                if (sortAscending) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                                contentDescription = if (sortAscending) "Sort ascending" else "Sort descending",
                                Modifier.size(18.dp),
                            )
                        }
                    }
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        InvoiceSort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                leadingIcon = {
                                    if (sort == option) Icon(Icons.Outlined.Check, contentDescription = null)
                                },
                                onClick = {
                                    sort = option
                                    showSortMenu = false
                                },
                            )
                        }
                    }
                }
            }
            PullToRefreshBox(isRefreshing = syncing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    visible.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("No invoices found", fontWeight = FontWeight.Bold)
                        Text(if (filter == InvoiceFilter.Open && dueDate != null) "Try a different due date or clear the filter."
                            else "Pull down to sync.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                        items(visible, key = { it.optString("id").ifEmpty { it.hashCode().toString() } }) { row ->
                            InvoiceCard(row, cache, api, showProduct, refresh, onLineError = {
                                if (!lineErrorReported) {
                                    lineErrorReported = true
                                    onMessage("Could not load some invoice products. Showing saved data.")
                                }
                            }) { onOpen(row) }
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = onAdd, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) }, text = { Text("New invoice") })
    }
    if (showDuePicker) {
        val state = rememberDatePickerState(initialSelectedDateMillis = localToPicker(
            dueDate ?: startOfToday()
        )
        )
        DatePickerDialog(
            onDismissRequest = { showDuePicker = false },
            confirmButton = { TextButton(onClick = {
                state.selectedDateMillis?.let { dueDate = pickerToLocal(it) }
                showDuePicker = false
            }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { showDuePicker = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

@Composable
private fun InvoiceCard(row: JSONObject, cache: OfflineCache, api: DolibarrApi, showProduct: Boolean,
                        refresh: Int, onLineError: () -> Unit, onClick: () -> Unit) {
    val due = formattedInvoiceDueDate(row)
    val address = invoiceClientAddress(row)
    val id = row.optString("id")
    val supplier = isSupplierInvoice(row)
    val showOpenProduct = showProduct && invoiceStatus(row) == "1"
    var lines by remember(id, showOpenProduct, refresh) { mutableStateOf<List<JSONObject>?>(null) }
    LaunchedEffect(cache, api, id, showOpenProduct, refresh) {
        if (!showOpenProduct || id.toLongOrNull()?.let { it > 0 } != true) return@LaunchedEffect
        try {
            lines = withContext(Dispatchers.IO) {
                cache.readInvoiceLines(id) ?: SyncService.refreshInvoiceLines(api, cache, id, supplier)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DolirestHttp", "Could not load lines for invoice $id.", e)
            onLineError()
        }
    }
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.ReceiptLong, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(invoiceListTitle(row, lines, showProduct), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                Text(row.optString("thirdparty_name").ifBlank { "Client ${row.optString("socid")}" }, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (address.isNotEmpty()) {
                    Spacer(Modifier.height(3.dp))
                    Text(address, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(invoiceRemaining(row), maxLines = 1, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                if (due.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(due, maxLines = 1, textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(4.dp))
                StatusBadge(invoiceBadgeLabel(row), invoiceBadgeStatus(row))
            }
        }
    }
}
