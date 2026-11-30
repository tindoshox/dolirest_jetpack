package za.co.smbi.dolirest.invoices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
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
import za.co.smbi.dolirest.SectionHeading
import za.co.smbi.dolirest.StatusBadge
import za.co.smbi.dolirest.workspace.SyncService
import za.co.smbi.dolirest.clients.SuggestField
import za.co.smbi.dolirest.dashboard.invoiceStatus
import za.co.smbi.dolirest.dashboard.isOverdue
import za.co.smbi.dolirest.errorText
import za.co.smbi.dolirest.payments.hasPaymentTypeIdentifier
import za.co.smbi.dolirest.payments.paymentAmount
import za.co.smbi.dolirest.payments.paymentDate
import za.co.smbi.dolirest.payments.paymentNumber
import za.co.smbi.dolirest.payments.paymentType
import za.co.smbi.dolirest.payments.paymentTypeLabel
import za.co.smbi.dolirest.payments.withPaymentRelations
import java.io.IOException

@Composable
private fun AmountLine(label: String, value: Double?, emphasize: Boolean = false) {
    val style = if (emphasize) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, Modifier.weight(1f), style = style, fontWeight = if (emphasize) FontWeight.ExtraBold else null)
        Text(value?.let { money(it) } ?: "—", style = style, fontWeight = if (emphasize) FontWeight.ExtraBold else FontWeight.SemiBold)
    }
}

@Composable
private fun TextCard(text: String) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Text(text, Modifier.padding(18.dp))
    }
}

@Composable
fun InvoiceDetails(
    invoice: JSONObject, cache: OfflineCache, api: DolibarrApi, refresh: Int,
    onChanged: () -> Unit = {}, onDeleted: () -> Unit = {}, onMessage: (String) -> Unit = {},
    onAddPayment: (JSONObject, Double) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmPaid by remember { mutableStateOf(false) }
    var warehouses by remember { mutableStateOf<List<Pair<Int, String>>?>(null) }
    var pdfBytes by remember { mutableStateOf<ByteArray?>(null) }
    val pdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val bytes = pdfBytes
        pdfBytes = null
        if (uri == null || bytes == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (e: ActivityNotFoundException) {
                    onMessage("PDF saved, but no app could open it. Open the file from your downloads or file manager.")
                }
            } catch (e: Exception) { onMessage("Could not save the PDF. Try again.") }
        }
    }
    var current by remember(invoice) { mutableStateOf(invoice) }
    var lines by remember(invoice) { mutableStateOf<List<JSONObject>?>(null) }
    var payments by remember(invoice) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember(invoice) { mutableStateOf(true) }
    var error by remember(invoice) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var paymentTypes by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var paymentTypesError by remember { mutableStateOf(false) }
    val id = invoice.optString("id")

    LaunchedEffect(id, payments) {
        if (payments.none { paymentTypeLabel(it, paymentTypes) == null && hasPaymentTypeIdentifier(
                it
            )
            }) return@LaunchedEffect
        val saved = withContext(Dispatchers.IO) { cache.readRows("payment_types").orEmpty() }
        paymentTypes = saved
        if (payments.none { paymentTypeLabel(it, saved) == null && hasPaymentTypeIdentifier(it) }) return@LaunchedEffect
        try {
            val types = withContext(Dispatchers.IO) {
                val rows = mutableListOf<JSONObject>()
                for (active in 0..1) {
                    api.forEachPage("setup/dictionary/payment_types", "&sortfield=code&sortorder=ASC&active=$active") { page ->
                        for (i in 0 until page.length()) rows.add(page.getJSONObject(i))
                    }
                }
                cache.replaceRows("payment_types", rows)
                rows
            }
            paymentTypes = types
            paymentTypesError = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DolirestHttp", "Could not refresh payment type labels.", e)
            paymentTypesError = true
        }
    }

    LaunchedEffect(invoice, refresh, reload) {
        loading = true
        error = null
        val cached = withContext(Dispatchers.IO) {
            val clients = cache.readRows("thirdparties") ?: emptyList()
            val invoices = cache.readRows("invoices") ?: emptyList()
            val cachedInvoice = withCustomerNames(
                invoices.filter { it.optString("id") == id },
                clients
            ).firstOrNull() ?: invoice
            val savedPayments = (if (id.toLongOrNull()?.let { it > 0 } == true) cache.readInvoicePayments(id) else null)
                ?: paymentsForInvoice(
                    cachedInvoice,
                    cache.readRows("paiements").orEmpty()
                )
            val allPayments = withPaymentRelations(savedPayments, clients, invoices)
            Triple(cachedInvoice, clients, allPayments) to
                if (id.toLongOrNull()?.let { it > 0 } == true) cache.readInvoiceLines(id) else null
        }
        val (data, savedLines) = cached
        current = data.first
        lines = savedLines
        payments = paymentsForInvoice(
            data.first,
            data.third
        )
        if (id.toLongOrNull()?.let { it > 0 } == true) {
            try {
                val live = withContext(Dispatchers.IO) { SyncService.refreshInvoice(api, cache, id) }
                val merged = JSONObject(data.first.toString()).also { copy -> live.keys().forEach { copy.put(it, live.get(it)) } }
                val liveLines = live.getJSONArray("lines")
                lines = List(liveLines.length()) { liveLines.getJSONObject(it) }
                current = merged
                payments = paymentsForInvoice(
                    merged,
                    data.third
                )
                val fresh = withContext(Dispatchers.IO) {
                    SyncService.syncInvoicePayments(api, cache, id)
                    val invoices = cache.readRows("invoices") ?: emptyList()
                    val rows = withPaymentRelations(
                        cache.readInvoicePayments(id).orEmpty(),
                        data.second,
                        invoices
                    )
                    paymentsForInvoice(merged, rows)
                }
                payments = fresh
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("DolirestHttp", "Invoice $id refresh failed: ${e.javaClass.simpleName}: ${e.message}", e)
                error = "Could not refresh this invoice or its payments. Showing saved data."
            }
        }
        loading = false
    }

    val isDraft = invoiceStatus(current) == "0"

    fun failure(e: Exception) = if (e is IOException) "Could not reach Dolibarr. Check your internet connection and try again." else errorText(
        e
    )

    fun downloadPdf() {
        busy = "pdf"
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    pdfBytesFromResponse(
                        api.send(
                            "PUT", "documents/builddoc",
                            JSONObject().put("modulepart", "invoice")
                                .put("original_file", invoiceDocumentPath(current))
                        )
                    )
                }
                pdfBytes = bytes
                pdfSaver.launch(pdfFileName(current) + ".pdf")
            } catch (e: Exception) { onMessage(failure(e)) }
            busy = null
        }
    }

    fun validateWith(warehouseId: Int) {
        busy = "validate"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    api.send("POST", "invoices/$id/validate", JSONObject().put("idwarehouse", warehouseId).put("notrigger", 0))
                    runCatching { SyncService.refreshClientInvoices(api, cache, current.optString("socid"), id) }
                }
                onMessage("Invoice validated successfully.")
                onChanged()
                reload++
            } catch (e: Exception) { onMessage(failure(e)) }
            busy = null
        }
    }

    fun startValidate() {
        busy = "validate"
        scope.launch {
            try {
                if (lines?.any { it.has("fk_product") && !it.isNull("fk_product") } != true) { validateWith(0); return@launch }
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
                when {
                    list.size > 1 -> { warehouses = list; busy = null }
                    else -> validateWith(list.firstOrNull()?.first ?: 0)
                }
            } catch (e: Exception) { onMessage(failure(e)); busy = null }
        }
    }

    fun setToPaid() {
        busy = "paid"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    api.send("POST", "invoices/$id/settopaid", JSONObject())
                    runCatching { SyncService.refreshClientInvoices(api, cache, current.optString("socid"), id) }
                }
                onMessage("Invoice marked as paid.")
                onChanged()
                reload++
            } catch (e: Exception) { onMessage(failure(e)) }
            busy = null
        }
    }

    fun deleteDraft() {
        busy = "delete"
        scope.launch {
            try {
                withContext(Dispatchers.IO) { api.delete("invoices/$id"); cache.deleteInvoice(id) }
                onMessage("Invoice draft deleted.")
                onDeleted()
            } catch (e: Exception) { onMessage(failure(e)); busy = null }
        }
    }
    val outstanding =
        invoiceOutstanding(current, payments)
    val due = formattedInvoiceDueDate(current)
    val date = formattedInvoiceDate(current)

    PullToRefreshBox(isRefreshing = loading, onRefresh = { reload++ }, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 12.dp)) }
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(18.dp)) {
                    Text(current.optString("thirdparty_name").ifBlank { "Third party ${current.optString("socid")}" },
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                    Spacer(Modifier.height(12.dp))
                    StatusBadge(
                        invoiceBadgeLabel(
                            current
                        ),
                        invoiceBadgeStatus(current)
                    )
                    if (date.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text("Invoice date: $date")
                    }
                    if (invoiceStatus(current) == "1" && due.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        val overdue = isOverdue(current)
                        Text("Due date: $due", color = if (overdue) MaterialTheme.colorScheme.error else Color.Unspecified,
                            fontWeight = if (overdue) FontWeight.Bold else null)
                    }
                    Spacer(Modifier.height(16.dp))
                    AmountLine("Invoice total",
                        invoiceTotalValue(current)
                    )
                    AmountLine("Total paid",
                        invoicePaidValue(current)
                    )
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    AmountLine("Outstanding", outstanding, emphasize = true)
                    Spacer(Modifier.height(16.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = ::downloadPdf, enabled = busy == null) {
                            if (busy == "pdf") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Outlined.Download, contentDescription = null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (busy == "pdf") "Downloading..." else "Download")
                        }
                        if (!isDraft && outstanding > 0) Button(onClick = { onAddPayment(current, outstanding) }, enabled = busy == null) {
                            Icon(Icons.Outlined.Add, contentDescription = null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Payment")
                        }
                        if (invoiceStatus(current) == "1" && outstanding <= 0.005 && !loading) Button(onClick = { confirmPaid = true }, enabled = busy == null) {
                            if (busy == "paid") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            else Icon(Icons.Outlined.TaskAlt, contentDescription = null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (busy == "paid") "Updating..." else "Set to paid")
                        }
                        if (isDraft) {
                            Button(onClick = ::startValidate, enabled = busy == null && lines != null) {
                                if (busy == "validate") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                else Icon(Icons.Outlined.CheckCircle, contentDescription = null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (busy == "validate") "Validating..." else "Validate draft")
                            }
                            OutlinedButton(onClick = { confirmDelete = true }, enabled = busy == null) {
                                if (busy == "delete") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Outlined.Delete, contentDescription = null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (busy == "delete") "Deleting..." else "Delete draft")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            SectionHeading(
                "Invoice lines",
                lines?.let { "${it.size} item${if (it.size == 1) "" else "s"}" } ?: "")
            Spacer(Modifier.height(8.dp))
            val displayedLines = lines
            when {
                displayedLines == null -> TextCard(if (loading) "Loading line items…" else "Line items are not available offline.")
                displayedLines.isEmpty() -> TextCard("No line items found for this invoice.")
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { displayedLines.forEach { LineCard(
                    invoiceLineView(it)
                ) } }
            }
            Spacer(Modifier.height(20.dp))
            SectionHeading("Payments", "${payments.size} associated")
            Spacer(Modifier.height(8.dp))
            if (paymentTypesError) Text("Could not refresh payment type labels. Showing available codes.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (isDraft) TextCard("This invoice is a draft. Draft invoices cannot receive payments until validated.")
            else if (payments.isEmpty()) TextCard("No payments are cached for this invoice.")
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                payments.forEach { p ->
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(paymentDate(p) ?: "—", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                paymentTypeLabel(p, paymentTypes) ?: paymentType(p), Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                paymentNumber(p), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                paymentAmount(p), Modifier.weight(1f), maxLines = 1, textAlign = TextAlign.End,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    if (confirmPaid) AlertDialog(
        onDismissRequest = { confirmPaid = false },
        title = { Text("Set invoice to paid?") },
        text = { Text("Nothing is owing on invoice ${current.optString("ref").trim()}. Mark it as paid in Dolibarr?") },
        confirmButton = { TextButton(onClick = { confirmPaid = false; setToPaid() }) { Text("Set to paid") } },
        dismissButton = { TextButton(onClick = { confirmPaid = false }) { Text("Cancel") } },
    )

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete draft invoice?") },
        text = { Text("Are you sure you want to delete invoice draft ${current.optString("ref").trim()}? This action cannot be undone.") },
        confirmButton = {
            TextButton(onClick = { confirmDelete = false; deleteDraft() }) { Text("Delete draft", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )

    warehouses?.let { list ->
        var text by remember { mutableStateOf("") }
        var chosen by remember { mutableStateOf<Int?>(null) }
        AlertDialog(
            onDismissRequest = { warehouses = null },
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
            confirmButton = { TextButton(enabled = chosen != null, onClick = { val w = chosen!!; warehouses = null; validateWith(w) }) { Text("Validate invoice") } },
            dismissButton = { TextButton(onClick = { warehouses = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LineCard(line: InvoiceLineView) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(38.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Inventory2, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(line.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(line.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Text(line.total, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
        }
    }
}
