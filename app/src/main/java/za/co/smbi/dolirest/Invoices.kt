package za.co.smbi.dolirest

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoiceList(cache: OfflineCache, refresh: Int, syncing: Boolean, onRefresh: () -> Unit, onAdd: () -> Unit, onOpen: (JSONObject) -> Unit) {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(InvoiceFilter.Open) }
    LaunchedEffect(cache, refresh) {
        rows = withContext(Dispatchers.IO) {
            withCustomerNames(cache.readRows("invoices") ?: emptyList(), cache.readRows("thirdparties") ?: emptyList())
        }
        loading = false
    }
    val visible = remember(rows, search, filter) { filterInvoices(rows, search, filter) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp
        Column(Modifier.fillMaxSize()) {
            val searchField: @Composable (Modifier) -> Unit = { m ->
                OutlinedTextField(search, { search = applyCase(it) }, m, singleLine = true,
                    placeholder = { Text("Search invoice or customer") },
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
            PullToRefreshBox(isRefreshing = syncing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    visible.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.ReceiptLong, contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text("No invoices found", fontWeight = FontWeight.Bold)
                        Text("Pull down to sync.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                        items(visible, key = { it.optString("id").ifEmpty { it.hashCode().toString() } }) { row ->
                            InvoiceCard(row) { onOpen(row) }
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(onClick = onAdd, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) }, text = { Text("New invoice") })
    }
}

@Composable
private fun InvoiceCard(row: JSONObject, onClick: () -> Unit) {
    val due = formattedInvoiceDueDate(row)
    val address = invoiceClientAddress(row)
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.ReceiptLong, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(row.optString("ref").ifBlank { "Invoice" }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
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
