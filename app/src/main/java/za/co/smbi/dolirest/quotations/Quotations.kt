package za.co.smbi.dolirest.quotations

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RequestQuote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RequestQuote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.StatusBadge
import za.co.smbi.dolirest.clients.quotationStatusLabel
import za.co.smbi.dolirest.clients.isSupplier
import za.co.smbi.dolirest.invoices.money
import za.co.smbi.dolirest.invoices.withCustomerNames
import za.co.smbi.dolirest.settings.applyCase
import za.co.smbi.dolirest.workspace.OfflineCache

@Composable
fun QuotationList(cache: OfflineCache, refresh: Int, refreshing: Boolean, onRefresh: () -> Unit, onAdd: () -> Unit, onOpen: (JSONObject) -> Unit) {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var suppliersExist by remember { mutableStateOf(false) }
    var supplierQuotations by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var filter by rememberSaveable { mutableStateOf(QuotationFilter.All) }
    var search by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(cache, refresh, supplierQuotations) {
        rows = withContext(Dispatchers.IO) {
            val clients = cache.readRows("thirdparties") ?: emptyList()
            val ids = clients.filter(::isSupplier).flatMap {
                listOf(it.optString("id"), it.optString("rowid"))
            }.filter { it.isNotBlank() }.map { it.toLongOrNull()?.toString() ?: it }.toSet()
            suppliersExist = ids.isNotEmpty()
            sortQuotationsByDate(
                withCustomerNames(
                    cache.readRows("proposals") ?: emptyList(),
                    cache.readRows("thirdparties") ?: emptyList()
                ).filter { quotationBelongsToSupplier(it, ids) == supplierQuotations }
            )
        }
        loading = false
    }
    val visible = remember(rows, search, filter) { filterQuotations(rows, search, filter) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(search, { search = applyCase(it) }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("Search quotation or customer") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (search.isNotEmpty()) IconButton(onClick = { search = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    QuotationFilter.entries.forEachIndexed { index, option ->
                        SegmentedButton(selected = filter == option, onClick = { filter = option },
                            shape = SegmentedButtonDefaults.itemShape(index, QuotationFilter.entries.size)) { Text(option.label, maxLines = 1) }
                    }
                }
                if (suppliersExist) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = !supplierQuotations,
                            onClick = { supplierQuotations = false },
                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                        ) { Text("Customer quotations") }
                        SegmentedButton(
                            selected = supplierQuotations,
                            onClick = { supplierQuotations = true },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                        ) { Text("Supplier quotations") }
                    }
                }
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    visible.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.RequestQuote, contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("No quotations found", fontWeight = FontWeight.Bold)
                        Text("Pull down to refresh.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 88.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                        items(visible, key = { it.optString("id").ifEmpty { it.hashCode().toString() } }) { row ->
                            Card(Modifier.fillMaxWidth().clickable { onOpen(row) }, shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(34.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                                        contentAlignment = Alignment.Center) {
                                        Icon(Icons.Rounded.RequestQuote, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                    Spacer(Modifier.width(16.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(row.optString("ref").ifBlank { "Quotation" }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                                        Spacer(Modifier.height(5.dp))
                                        Text(row.optString("thirdparty_name").ifBlank { row.optString("socname").ifBlank {
                                            if (supplierQuotations) "Supplier" else "Customer"
                                        } }, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(Modifier.width(16.dp))
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            money(
                                                quotationTotal(row)
                                            ), maxLines = 1, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                                        Spacer(Modifier.height(4.dp))
                                        StatusBadge(quotationStatusLabel(row), quotationStatus(row))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = onAdd, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) }, text = { Text("New quotation") })
    }
}
