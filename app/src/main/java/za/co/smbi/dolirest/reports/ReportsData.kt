package za.co.smbi.dolirest.reports

import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

data class ReportDefinition(
    val id: String,
    val name: String,
    val startDate: Boolean = false,
    val endDate: Boolean = false,
    val startPeriod: Boolean = false,
    val endPeriod: Boolean = false,
    val startReceipt: Boolean = false,
    val endReceipt: Boolean = false,
    val group: Boolean = false,
    val groupRequired: Boolean = false,
) {
    /** Body for `PUT reports/builddoc`; only the parameters this report uses are included. */
    fun request(
        groupId: String? = null, fromDate: String? = null, toDate: String? = null,
        fromPeriod: String? = null, toPeriod: String? = null, fromReceipt: String? = null, toReceipt: String? = null,
    ): JSONObject = JSONObject().apply {
        put("reportid", id)
        if (group && groupId != null) put("groupid", groupId)
        if (startDate && fromDate != null) put("startdate", fromDate)
        if (endDate && toDate != null) put("enddate", toDate)
        if (startPeriod && fromPeriod != null) put("startperiod", fromPeriod)
        if (endPeriod && toPeriod != null) put("endperiod", toPeriod)
        if (startReceipt && fromReceipt != null) put("startreceipt", fromReceipt)
        if (endReceipt && toReceipt != null) put("endreceipt", toReceipt)
    }

    companion object {
        val all = listOf(
            ReportDefinition("balances", "Balances", group = true, groupRequired = true),
            ReportDefinition("receipts_mobile", "Receipts", startDate = true, endDate = true),
            ReportDefinition("receipts", "Receipts (A4)", startDate = true, endDate = true),
            ReportDefinition("daily_totals", "Daily Totals", startPeriod = true),
            ReportDefinition("monthly_totals", "Monthly Totals", startPeriod = true, endPeriod = true),
            ReportDefinition("percentage", "Performance", startPeriod = true),
            ReportDefinition("overdue", "Overdue", startDate = true, endDate = true, group = true),
            ReportDefinition("sales", "Sales", startDate = true, endDate = true, group = true),
            ReportDefinition("returns", "Returns", startDate = true, endDate = true, group = true),
            ReportDefinition("receiptbook", "Receipt Book", startReceipt = true, endReceipt = true),
            ReportDefinition("stock", "Stock"),
        )
    }
}

/** Keeps states Dolibarr marks active; rows without an `active` field are kept. */
fun activeRows(rows: List<JSONObject>): List<JSONObject> = rows.filter { row ->
    val v = row.opt("active")?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.lowercase()
    v.isNullOrEmpty() || (v != "0" && v != "false")
}

private val shortMonths = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** The current month and the 24 before it, as `Mon-yyyy`. */
fun reportPeriods(now: Calendar = Calendar.getInstance()): List<String> = List(25) { offset ->
    val c = (now.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, -offset) }
    "${shortMonths[c.get(Calendar.MONTH)]}-${c.get(Calendar.YEAR)}"
}

fun reportFileName(report: ReportDefinition): String = report.id.replace(Regex("[^A-Za-z0-9._-]"), "_")

fun reportDateText(millis: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = millis }
    return String.format(Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
}
