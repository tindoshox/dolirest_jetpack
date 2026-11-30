package za.co.smbi.dolirest.quotations

import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import za.co.smbi.dolirest.SectionHeading
import za.co.smbi.dolirest.StatusBadge
import za.co.smbi.dolirest.clients.quotationStatusLabel
import za.co.smbi.dolirest.errorText
import za.co.smbi.dolirest.invoices.invoiceLineView
import za.co.smbi.dolirest.invoices.money
import za.co.smbi.dolirest.invoices.pdfBytesFromResponse
import za.co.smbi.dolirest.invoices.pdfFileName
import za.co.smbi.dolirest.invoices.withCustomerNames
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import java.io.IOException

@Composable
fun QuotationDetails(
    quotation: JSONObject, cache: OfflineCache, api: DolibarrApi, refresh: Int,
    onChanged: () -> Unit, onDeleted: () -> Unit, onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pdfBytes by remember { mutableStateOf<ByteArray?>(null) }
    var current by remember(quotation) { mutableStateOf(quotation) }
    var lines by remember(quotation) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var loading by remember(quotation) { mutableStateOf(true) }
    var error by remember(quotation) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val id = quotation.optString("id")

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

    LaunchedEffect(quotation, refresh, reload) {
        loading = true
        error = null
        withContext(Dispatchers.IO) {
            val clients = cache.readRows("thirdparties") ?: emptyList()
            val cached = withCustomerNames(
                (cache.readRows(
                    "proposals"
                ) ?: emptyList()).filter { it.optString("id") == id }, clients
            )
                .firstOrNull() ?: quotation
            current = cached
            if (id.toIntOrNull() != null) {
                try {
                    val live = SyncService.refreshClientQuotations(api, cache, cached.optString("socid"), id)
                    if (live != null) {
                        current = JSONObject(cached.toString()).also { copy -> live.keys().forEach { copy.put(it, live.get(it)) } }
                        val array = live.optJSONArray("lines") ?: JSONArray()
                        lines = List(array.length()) { array.optJSONObject(it) }.filterNotNull()
                    }
                } catch (e: Exception) {
                    Log.e("DolirestHttp", "Quotation $id refresh failed: ${e.javaClass.simpleName}: ${e.message}", e)
                    error = "Could not refresh this quotation. Showing saved data."
                }
            }
        }
        loading = false
    }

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
                            JSONObject().put("modulepart", "propal")
                                .put("original_file", quotationDocumentPath(current))
                        )
                    )
                }
                pdfBytes = bytes
                pdfSaver.launch(pdfFileName(current) + ".pdf")
            } catch (e: Exception) { onMessage(failure(e)) }
            busy = null
        }
    }

    fun validate() {
        busy = "validate"
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    api.send("POST", "proposals/$id/validate", JSONObject().put("notrigger", 0))
                    SyncService.refreshClientQuotations(api, cache, current.optString("socid"), id)
                }
                onMessage("Quotation validated successfully.")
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
                withContext(Dispatchers.IO) { api.delete("proposals/$id"); cache.deleteRow("proposals", id) }
                onMessage("Quotation draft deleted.")
                onDeleted()
            } catch (e: Exception) { onMessage(failure(e)); busy = null }
        }
    }

    val isDraft = quotationStatus(current) == "0"
    val customerRef = current.optString("ref_client").trim()

    PullToRefreshBox(isRefreshing = loading, onRefresh = { reload++ }, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 32.dp)) {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 12.dp)) }
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(current.optString("thirdparty_name").ifBlank { current.optString("socname").ifBlank { "Customer" } },
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                            Text(current.optString("ref").ifBlank { "Quotation" }, style = MaterialTheme.typography.bodyMedium)
                            if (customerRef.isNotEmpty()) Text("Ref: $customerRef", style = MaterialTheme.typography.bodySmall)
                        }
                        StatusBadge(quotationStatusLabel(current), quotationStatus(current))
                    }
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Total Amount", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text(
                            money(
                                quotationTotal(
                                    current
                                )
                            ), style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(16.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = ::downloadPdf, enabled = busy == null) {
                            if (busy == "pdf") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Outlined.Download, contentDescription = null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (busy == "pdf") "Downloading..." else "Download")
                        }
                        if (isDraft) {
                            Button(onClick = ::validate, enabled = busy == null) {
                                if (busy == "validate") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                else Icon(Icons.Outlined.CheckCircle, contentDescription = null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (busy == "validate") "Validating..." else "Validate")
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
            SectionHeading("Line items", "${lines.size} item${if (lines.size == 1) "" else "s"}")
            Spacer(Modifier.height(8.dp))
            if (lines.isEmpty()) Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Text(if (loading) "Loading line items…" else "No detailed line items recorded.", Modifier.padding(18.dp))
            } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lines.forEach { line ->
                    val view = invoiceLineView(line)
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
                            Box(Modifier.size(38.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.Inventory2, contentDescription = null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(view.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(4.dp))
                                Text(view.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(view.total, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete quotation draft?") },
        text = { Text("This will permanently delete quotation draft ${current.optString("ref").trim()} from Dolibarr.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; deleteDraft() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}
