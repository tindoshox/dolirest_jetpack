package za.co.smbi.dolirest.reports

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.clients.Dropdown
import za.co.smbi.dolirest.clients.FormField
import za.co.smbi.dolirest.clients.StateOption
import za.co.smbi.dolirest.clients.stateOptions
import za.co.smbi.dolirest.errorText
import za.co.smbi.dolirest.invoices.formatDate
import za.co.smbi.dolirest.invoices.localToPicker
import za.co.smbi.dolirest.invoices.pdfBytesFromResponse
import za.co.smbi.dolirest.invoices.pickerToLocal
import za.co.smbi.dolirest.invoices.startOfToday
import java.io.IOException

@Composable
fun Reports(cache: OfflineCache, api: DolibarrApi, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val periods = remember { reportPeriods() }
    var groups by remember { mutableStateOf<List<StateOption>>(emptyList()) }
    var report by remember { mutableStateOf<ReportDefinition?>(null) }
    var groupId by remember { mutableStateOf<String?>(null) }
    var fromPeriod by remember { mutableStateOf<String?>(null) }
    var toPeriod by remember { mutableStateOf<String?>(null) }
    var fromDate by remember { mutableLongStateOf(startOfToday()) }
    var toDate by remember { mutableLongStateOf(startOfToday()) }
    var fromReceipt by remember { mutableStateOf("") }
    var toReceipt by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf<String?>(null) }
    var submitted by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var pdfBytes by remember { mutableStateOf<ByteArray?>(null) }

    LaunchedEffect(cache) {
        groups = withContext(Dispatchers.IO) {
            stateOptions(
                activeRows(
                    cache.readRows("states") ?: emptyList()
                )
            )
        }
    }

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
                    onMessage("Report saved, but no app could open it. Open the file from your downloads or file manager.")
                }
            } catch (e: Exception) { onMessage("Could not save the report. Try again.") }
        }
    }

    fun problem(r: ReportDefinition): String? = when {
        r.startDate && r.endDate && toDate < fromDate -> "End date must be on or after the start date."
        r.group && r.groupRequired && (groups.isEmpty() || groupId == null) -> "Select a group."
        r.startPeriod && fromPeriod == null -> "Select the start period."
        r.endPeriod && toPeriod == null -> "Select the end period."
        r.startReceipt && fromReceipt.trim().length < 3 -> "Enter the start receipt."
        r.endReceipt && toReceipt.trim().length < 3 -> "Enter the end receipt."
        else -> null
    }

    fun generate() {
        val r = report ?: return
        submitted = true
        problem(r)?.let { onMessage(it); return }
        val body = r.request(groupId,
            reportDateText(fromDate),
            reportDateText(toDate), fromPeriod, toPeriod,
            fromReceipt.trim(), toReceipt.trim())
        loading = true
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    pdfBytesFromResponse(
                        api.send(
                            "PUT",
                            "reports/builddoc",
                            body
                        )
                    )
                }
                pdfBytes = bytes
                pdfSaver.launch(reportFileName(r) + ".pdf")
            } catch (e: Exception) {
                onMessage(if (e is IOException) "Could not reach Dolibarr. Check your internet connection and try again." else errorText(
                    e
                )
                )
            }
            loading = false
        }
    }

    val current = report
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SearchableDropdown(
            "Report",
            Icons.Outlined.PictureAsPdf,
            ReportDefinition.all,
            current,
            { it.name },
            Modifier.fillMaxWidth(),
            placeholder = "Select a report",
            enabled = !loading,
            error = null,
        ) {
            report = it; groupId = null; fromPeriod = null; toPeriod = null; submitted = false
        }
        if (submitted && current == null) Text("Please select a report", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (current != null) {
            if (current.startDate) DateField("From date", fromDate, !loading) { picking = "from" }
            if (current.endDate) DateField("To date", toDate, !loading) { picking = "to" }
            if (current.group) {
                SearchableDropdown("Group", Icons.Outlined.Groups, groups, groups.firstOrNull { it.id == groupId },
                    { it.label }, Modifier.fillMaxWidth(), placeholder = if (groups.isEmpty()) "No groups available" else "Select group",
                    enabled = groups.isNotEmpty() && !loading,
                    error = if (submitted && current.groupRequired && groupId == null) "Group is required" else null) { groupId = it.id }
            }
            if (current.startPeriod) Dropdown(

                "Start period",
                Icons.Outlined.CalendarMonth,
                periods,
                fromPeriod ?: periods.first(),
                { it },
                Modifier.fillMaxWidth(),
                placeholder = if (fromPeriod == null) "Select period" else null,
                enabled = !loading
            ) { fromPeriod = it }
            if (current.endPeriod) Dropdown(
                "End period",
                Icons.Outlined.CalendarMonth,
                periods,
                toPeriod ?: periods.first(),
                { it },
                Modifier.fillMaxWidth(),
                placeholder = if (toPeriod == null) "Select period" else null,
                enabled = !loading
            ) { toPeriod = it }
            if (current.startReceipt) FormField(Modifier,
                fromReceipt, { fromReceipt = it }, "Start receipt",
                Icons.AutoMirrored.Outlined.ReceiptLong,
                KeyboardType.Number, if (current.endReceipt) ImeAction.Next else ImeAction.Done,
                error = if (submitted && fromReceipt.trim().length < 3) "Start receipt is required" else null
            )
            if (current.endReceipt) FormField(Modifier,
                toReceipt,
                { toReceipt = it },
                "End receipt",
                Icons.AutoMirrored.Outlined.ReceiptLong,
                KeyboardType.Number,
                ImeAction.Done,
                error = if (submitted && toReceipt.trim().length < 3) "End receipt is required" else null
            )
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = { if (current == null) submitted = true else generate() }, enabled = !loading, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.Outlined.PictureAsPdf, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (loading) "Generating report..." else "Generate report")
        }
    }

    picking?.let { which ->
        val state = rememberDatePickerState(initialSelectedDateMillis = localToPicker(
            if (which == "from") fromDate else toDate
        ),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = pickerToLocal(
                    utcTimeMillis
                ) <= startOfToday()
            })
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val picked =
                            pickerToLocal(it)
                        if (which == "from") { fromDate = picked; if (toDate < picked) toDate = picked } else toDate = picked
                    }
                    picking = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}

@Composable
internal fun DateField(label: String, millis: Long, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Icon(Icons.Outlined.CalendarToday, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("$label: ${formatDate(millis)}", Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> SearchableDropdown(
    label: String, icon: ImageVector, options: List<T>, selected: T?,
    text: (T) -> String, modifier: Modifier, placeholder: String, enabled: Boolean, error: String?, onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    val matches = remember(options, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) options else options.filter { text(it).lowercase().contains(q) }
    }
    ExposedDropdownMenuBox(
        expanded && enabled,
        {
            expanded = it
            if (it) {
                query = ""
                editing = true
            } else {
                editing = false
                query = ""
            }
        },
        modifier,
    ) {
        OutlinedTextField(
            if (editing) query else selected?.let(text) ?: "",
            { query = it; editing = true; expanded = true },
            Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable).fillMaxWidth(),
            singleLine = true, enabled = enabled, label = { Text(label) }, placeholder = { Text(placeholder) },
            leadingIcon = { Icon(icon, contentDescription = null) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded && enabled) },
            isError = error != null, supportingText = error?.let { { Text(it) } },
        )
        ExposedDropdownMenu(expanded && enabled, { expanded = false; editing = false; query = "" }) {
            if (matches.isEmpty()) DropdownMenuItem(text = { Text("No matches") }, onClick = {}, enabled = false)
            matches.forEach { option ->
                DropdownMenuItem(text = { Text(text(option), maxLines = 1) },
                    onClick = { onSelect(option); expanded = false; editing = false; query = "" })
            }
        }
    }
}
