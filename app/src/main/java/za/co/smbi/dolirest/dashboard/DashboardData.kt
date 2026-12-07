package za.co.smbi.dolirest.dashboard

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private fun JSONObject.text(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

private fun nested(source: JSONObject?, vararg keys: String): JSONObject? {
    if (source == null) return null
    for (key in keys) source.optJSONObject(key)?.let { return it }
    return source
}

data class DashboardIdentity(val companyName: String?, val userName: String?)

fun dashboardIdentity(company: JSONObject?, user: JSONObject?): DashboardIdentity {
    val c = nested(company, "company", "data")
    val u = nested(user, "user", "data")
    return DashboardIdentity(
        c?.text("name", "companyname", "company_name", "nom"),
        u?.text("firstname", "first_name") ?: u?.text("login", "username"),
    )
}

fun toMillis(value: Any?): Long? {
    val number = when (value) {
        null, JSONObject.NULL -> return null
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull() ?: return runCatching {
            OffsetDateTime.parse(value.trim()).toInstant().toEpochMilli()
        }.recoverCatching {
            LocalDateTime.parse(value.trim().replace(' ', 'T'))
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.recoverCatching {
            LocalDate.parse(value.trim().take(10)).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()
        else -> return null
    }
    return if (abs(number) >= 1e12) number.toLong() else (number * 1000).toLong()
}

fun invoiceStatus(row: JSONObject): String = row.text("status", "statut") ?: ""

fun isCreditNote(row: JSONObject): Boolean = row.text("type") == "2"

fun isOverdue(row: JSONObject, now: Long = System.currentTimeMillis()): Boolean {
    if (invoiceStatus(row) != "1") return false
    val due = row.text("date_lim_reglement", "date_limite")?.toLongOrNull() ?: return false
    return due * 1000 < now
}

fun invoiceStatusLabel(row: JSONObject): String = when (invoiceStatus(row)) {
    "0" -> "Draft"
    "1" -> "Open"
    "2" -> "Paid"
    else -> "Status unavailable"
}

fun invoiceAmount(row: JSONObject): String =
    row.text("total_ttc", "total")?.toDoubleOrNull()?.let { String.format(Locale.US, "%.2f", it) } ?: ""

private fun invoiceCreationMillis(invoice: JSONObject): Long? =
    toMillis(invoice.opt("date_creation")) ?: toMillis(invoice.opt("datec"))

fun invoicesNewestFirst(invoices: List<JSONObject>): List<JSONObject> =
    invoices.filterNot(::isCreditNote).withIndex().sortedWith(
        compareBy(
            { invoiceCreationMillis(it.value) == null },
            { -(invoiceCreationMillis(it.value) ?: 0L) },
            { it.index },
        )
    ).map { it.value }

fun paymentsReceivedThisMonth(payments: List<JSONObject>, now: Date = Date()): Double {
    val current = Calendar.getInstance().apply { time = now }
    return payments.sumOf { payment ->
        val millis = toMillis(payment.opt("datep") ?: payment.opt("date") ?: payment.opt("date_creation"))
            ?: return@sumOf 0.0
        val date = Calendar.getInstance().apply { timeInMillis = millis }
        if (date.get(Calendar.YEAR) != current.get(Calendar.YEAR) ||
            date.get(Calendar.MONTH) != current.get(Calendar.MONTH)
        ) 0.0 else payment.text("amount", "montant")?.toDoubleOrNull() ?: 0.0
    }
}
