package za.co.smbi.dolirest

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import za.co.smbi.dolirest.invoices.localToPicker
import za.co.smbi.dolirest.invoices.pdfBytesFromResponse
import za.co.smbi.dolirest.invoices.pickerToLocal
import za.co.smbi.dolirest.invoices.startOfToday
import za.co.smbi.dolirest.reports.DateField
import za.co.smbi.dolirest.reports.reportDateText
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.DolibarrApi

fun statementPayload(socid: String, startMillis: Long, endMillis: Long): JSONObject {
    if (startMillis > endMillis) throw ApiException("The start date must not be after the end date.")
    return JSONObject().put("socid", socid).put("startdate", reportDateText(startMillis)).put("enddate",
        reportDateText(endMillis)
    )
}

fun statementFileName(response: String, fallback: String): String {
    val name = runCatching { JSONObject(response).optString("filename") }.getOrDefault("")
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
    return name.ifEmpty { fallback }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerStatementDialog(api: DolibarrApi, socid: String, onMessage: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var start by remember { mutableLongStateOf(startOfToday()) }
    var end by remember { mutableLongStateOf(startOfToday()) }
    var picking by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pdfBytes by remember { mutableStateOf<ByteArray?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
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
            onDismiss()
        }
    }

    fun generate() {
        error = null
        val body = try { statementPayload(socid, start, end) } catch (e: ApiException) { error = e.message; return }
        busy = true
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) { api.send("PUT", "customerstatement/builddoc", body) }
                pdfBytes = pdfBytesFromResponse(text)
                saver.launch(statementFileName(text, "statement.pdf"))
            } catch (e: Exception) {
                error = if (e is java.io.IOException) "Could not reach Dolibarr. Check your internet connection and try again." else errorText(e)
            }
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Customer statement") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                DateField("Start date", start, !busy) { picking = "start" }
                DateField("End date", end, !busy) { picking = "end" }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::generate, enabled = !busy) { Text(if (busy) "Generating..." else "Generate") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )

    picking?.let { which ->
        val state = rememberDatePickerState(initialSelectedDateMillis = localToPicker(if (which == "start") start else end))
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val picked = pickerToLocal(it)
                        if (which == "start") { start = picked; if (end < picked) end = picked } else end = picked
                    }
                    picking = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}
