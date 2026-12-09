package za.co.smbi.dolirest.clients

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.RequestQuote
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.CustomerStatementDialog
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.SectionHeading
import za.co.smbi.dolirest.dashboard.invoiceAmount
import za.co.smbi.dolirest.dashboard.invoiceStatusLabel

@Composable
private fun DetailLine(label: String, value: String, onClick: (() -> Unit)? = null) {
    if (value.isBlank()) return
    Row(Modifier.padding(top = 8.dp)) {
        Text(
            label,
            Modifier.width(82.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold
        )
        if (onClick == null) Text(value, Modifier.weight(1f))
        else Text(
            buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline
                    )
                ) { append(value) }
            },
            Modifier.weight(1f).clickable(onClick = onClick),
        )
    }
}

@Composable
private fun AssociatedRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    amount: String,
    onClick: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(icon, contentDescription = null) },
            headlineContent = { Text(title) },
            supportingContent = { Text(subtitle) },
            trailingContent = { Text(amount) },
        )
    }
}

@Composable
private fun EmptyCard(text: String) {
    Card(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Text(text, Modifier.padding(18.dp))
    }
}

@Composable
fun ClientDetails(
    client: JSONObject,
    cache: OfflineCache,
    refresh: Int,
    syncing: Boolean,
    quotationsEnabled: Boolean,
    onRefresh: () -> Unit,
    onOpenInvoice: (JSONObject) -> Unit,
    onOpenQuotation: (JSONObject) -> Unit,
    api: DolibarrApi? = null,
    onMessage: (String) -> Unit = {},
    onNewInvoice: (JSONObject) -> Unit = {},
    onEdit: (JSONObject) -> Unit = {},
    onDelete: suspend (JSONObject) -> String? = { null },
) {
    val context = LocalContext.current
    var party by remember(client) { mutableStateOf(client) }
    var invoices by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var quotations by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var states by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var countries by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    val id = clientField(client, "id", "rowid")
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteScope = rememberCoroutineScope()
    var statementOpen by remember { mutableStateOf(false) }
    val partyLabel = if (isSupplier(party)) "supplier" else "customer"

    LaunchedEffect(client, refresh) {
        withContext(Dispatchers.IO) {
            cache.readRows("thirdparties")?.firstOrNull { it.optString("id") == id }?.let { fresh ->
                val merged = JSONObject(client.toString())
                fresh.keys().forEach { merged.put(it, fresh.get(it)) }
                party = merged
            }
            val invoiceRows = cache.readRows(if (isSupplier(client)) "supplierinvoices" else "invoices") ?: emptyList()
            invoices = invoicesForClient(invoiceRows, id).map { row ->
                JSONObject(row.toString()).put("invoice_source", if (isSupplier(client)) "supplier" else "customer")
            }
            quotations = invoicesForClient(cache.readRows("proposals") ?: emptyList(), id)
            states = cache.readRows("states") ?: emptyList()
            countries = cache.readRows("countries") ?: emptyList()
        }
    }

    fun dial(number: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
        } catch (error: ActivityNotFoundException) {
            message = "Could not open the phone dialer."
        }
    }

    val phone = clientField(party, "phone", "tel")
    val mobile = clientField(party, "phone_mobile", "mobile", "mobile_phone")
    if (statementOpen && api != null) CustomerStatementDialog(api, id, onMessage) {
        statementOpen = false
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete $partyLabel?") },
        text = { Text("Delete ${clientDetailName(party)} from Dolibarr?") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                deleteScope.launch { onDelete(party)?.let { message = it } }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
    PullToRefreshBox(
        isRefreshing = syncing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 28.dp)
        ) {
            message?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            Card(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text(
                        clientDetailName(party),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(Modifier.height(4.dp))
                    DetailLine("Type", clientDetailType(party))
                    DetailLine("Address", clientAddress(party))
                    DetailLine(
                        "", listOf(
                        locationName(
                            states,
                            clientField(party, "state_id"),
                            clientField(party, "state_code"),
                            clientField(party, "state")
                        ),
                        locationName(
                            countries,
                            clientField(party, "country_id", "fk_pays"),
                            clientField(party, "country_code"),
                            clientField(party, "country")
                        ),
                    ).filter { it.isNotBlank() }.joinToString(", ")
                    )
                    DetailLine(
                        "Phone",
                        phone,
                        phone.takeIf { it.isNotBlank() }?.let { { dial(it) } })
                    DetailLine(
                        "Mobile",
                        mobile,
                        mobile.takeIf { it.isNotBlank() }?.let { { dial(it) } })
                    DetailLine("Fax", clientField(party, "fax"))
                    DetailLine("Email", clientField(party, "email"))
                }
            }
            Spacer(Modifier.height(16.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = { onNewInvoice(party) }) {
                    Icon(Icons.Rounded.Add, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Invoice")
                }
                Button(onClick = { onEdit(party) }) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Edit ")
                }
                if (api != null && isCustomer(party) && id.isNotEmpty() && invoices.isNotEmpty()) OutlinedButton(
                    onClick = { statementOpen = true }) {
                    Icon(
                        Icons.Outlined.Description,
                        contentDescription = null,
                        Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Statement")
                }
                if (invoices.isEmpty() && id.isNotEmpty()) Button(
                    onClick = {
                        confirmDelete = true
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Delete")
                }
            }
            if (quotationsEnabled) {
                Spacer(Modifier.height(20.dp))
                SectionHeading("Quotations", "${quotations.size} associated")
                Spacer(Modifier.height(8.dp))
                if (quotations.isEmpty()) EmptyCard("No quotations are cached for this $partyLabel.")
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    quotations.forEach { q ->
                        AssociatedRow(
                            Icons.Outlined.RequestQuote, q.optString("ref").ifBlank { "Quotation" },
                            quotationStatusLabel(q), invoiceAmount(q)
                        ) { onOpenQuotation(q) }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            SectionHeading("Invoices", "${invoices.size} associated")
            Spacer(Modifier.height(8.dp))
            if (invoices.isEmpty()) EmptyCard("No invoices are cached for this $partyLabel.")
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                invoices.forEach { inv ->
                    AssociatedRow(
                        Icons.AutoMirrored.Outlined.ReceiptLong,
                        inv.optString("ref").ifBlank { "Invoice" },
                        invoiceStatusLabel(inv),
                        invoiceAmount(inv)
                    ) { onOpenInvoice(inv) }
                }
            }
        }
    }
}
