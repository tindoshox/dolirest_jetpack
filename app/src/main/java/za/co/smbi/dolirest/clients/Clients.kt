package za.co.smbi.dolirest.clients

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.settings.applyCase

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> Dropdown(
    label: String, icon: ImageVector, options: List<T>, selected: T,
    text: (T) -> String, modifier: Modifier = Modifier, placeholder: String? = null, enabled: Boolean = true, onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded && enabled, { expanded = it }, modifier) {
        OutlinedTextField(
            if (placeholder != null) "" else text(selected), {}, Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
            readOnly = true, singleLine = true, label = { Text(label) }, enabled = enabled,
            placeholder = placeholder?.let { { Text(it) } },
            leadingIcon = { Icon(icon, contentDescription = null) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
        )
        ExposedDropdownMenu(expanded && enabled, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(text(option), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { onSelect(option); expanded = false })
            }
        }
    }
}

@Composable
fun ClientList(cache: OfflineCache, refresh: Int, refreshing: Boolean, showStateFilter: Boolean, onRefresh: () -> Unit, onAdd: () -> Unit, onOpen: (JSONObject) -> Unit) {
    var rows by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var states by remember { mutableStateOf<List<StateOption>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var search by rememberSaveable { mutableStateOf("") }
    var stateId by rememberSaveable { mutableStateOf("") }
    var party by rememberSaveable { mutableStateOf(PartyFilter.Customers) }
    val listState = rememberLazyListState()
    LaunchedEffect(cache, refresh) {
        withContext(Dispatchers.IO) {
            rows = cache.readRows("thirdparties") ?: emptyList()
            states = stateOptions(cache.readRows("states") ?: emptyList())
        }
        loading = false
    }
    val allStates = remember(states) { listOf(StateOption("", "All states")) + states }
    val hasNonCustomerClients = remember(rows) { rows.any { isSupplier(it) } }
    val appliedParty = if (hasNonCustomerClients) party else PartyFilter.Customers
    val visible = remember(rows, search, stateId, appliedParty) {
        filterClients(
            rows,
            search,
            stateId,
            appliedParty
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 1000.dp
        Column(Modifier.fillMaxSize()) {
            val searchField: @Composable (Modifier) -> Unit = { m ->
                OutlinedTextField(search, { search = applyCase(it) }, m, singleLine = true,
                    placeholder = { Text("Name, address, town or phone", minLines = 1) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    trailingIcon = {
                        if (search.isNotEmpty()) IconButton(onClick = { search = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
            }
            val stateDropdown: @Composable (Modifier) -> Unit = { m ->
                Dropdown("Filter by state or province", Icons.Outlined.LocationOn, allStates,
                    allStates.firstOrNull { it.id == stateId } ?: allStates.first(), { it.label }, m) { stateId = it.id }
            }
            val partySelector: @Composable (Modifier) -> Unit = { m ->
                SingleChoiceSegmentedButtonRow(m) {
                    PartyFilter.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = party == option,
                            onClick = { party = option },
                            shape = SegmentedButtonDefaults.itemShape(index, PartyFilter.entries.size),
                        ) { Text(option.label, maxLines = 1) }
                    }
                }
            }
            if (wide) Row(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                searchField(Modifier.weight(1f)); if(showStateFilter) stateDropdown(Modifier.width(240.dp))
                if (hasNonCustomerClients) partySelector(Modifier.width(360.dp))
            } else Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                searchField(Modifier.fillMaxWidth()); if(showStateFilter) stateDropdown(Modifier.fillMaxWidth())
                if (hasNonCustomerClients) partySelector(Modifier.fillMaxWidth())
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                visible.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Groups, contentDescription = null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text("No clients found", fontWeight = FontWeight.Bold)
                    Text("Sync to refresh your saved clients.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> LazyColumn(state = listState, contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(visible, key = { it.optString("id").ifEmpty { it.hashCode().toString() } }) { row ->
                        val name = clientName(row)
                        Card(Modifier.fillMaxWidth().clickable { onOpen(row) }, shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                leadingContent = {
                                    Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                                        contentAlignment = Alignment.Center) {
                                        Text(name.first().uppercase(), fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                                    }
                                },
                                headlineContent = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold) },
                                supportingContent = {
                                    Column(Modifier.padding(top = 5.dp)) {
                                        clientLocation(row).takeIf { it.isNotEmpty() }?.let {
                                            Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            clientType(row), Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(30.dp))
                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                                    }
                                },
                                trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                            )
                        }
                    }
                }
            }
            }
        }
        ExtendedFloatingActionButton(onClick = onAdd, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 16.dp),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) }, text = { Text("Add client") })
    }
}
