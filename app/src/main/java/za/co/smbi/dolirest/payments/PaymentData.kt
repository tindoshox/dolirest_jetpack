package za.co.smbi.dolirest.payments

import org.json.JSONObject
import org.json.JSONArray
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.dashboard.toMillis
import java.net.URLEncoder

private fun JSONObject.txt(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } ?: ""

private val monthNames = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December",
)

/** A calendar month, as (year, zero-based month). */
data class PaymentMonth(val year: Int, val month: Int)

internal fun paymentMonthAt(millis: Long): PaymentMonth =
    Calendar.getInstance().apply { timeInMillis = millis }
        .let { PaymentMonth(it.get(Calendar.YEAR), it.get(Calendar.MONTH)) }

internal fun nextMonthDueDate(paymentDate: Long): Long =
    Calendar.getInstance().apply { timeInMillis = paymentDate; add(Calendar.MONTH, 1) }.timeInMillis

internal fun capturePaymentAndUpdateDueDate(
    invoiceId: String, payment: JSONObject, dueDate: Long,
    send: (String, String, JSONObject) -> String,
): Exception? {
    send("POST", "invoices/paymentsdistributed", payment)
    return try {
        send("PUT", "invoices/$invoiceId", JSONObject().put("date_lim_reglement", dueDate / 1000))
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e
    }
}

fun paymentMonthStart(month: PaymentMonth): Long =
    Calendar.getInstance().apply { clear(); set(month.year, month.month, 1) }.timeInMillis

internal fun shiftPaymentMonth(month: PaymentMonth, offset: Int): PaymentMonth =
    Calendar.getInstance().apply {
        clear(); set(month.year, month.month, 1); add(Calendar.MONTH, offset)
    }.let { PaymentMonth(it.get(Calendar.YEAR), it.get(Calendar.MONTH)) }

internal fun paymentRangeQuery(first: PaymentMonth, endExclusive: PaymentMonth): String {
    fun day(month: PaymentMonth) = String.format(Locale.US, "%04d-%02d-01", month.year, month.month + 1)
    val filter = "(t.datep:>=:'${day(first)}') and (t.datep:<:'${day(endExclusive)}')"
    return "&sortfield=t.rowid&sortorder=ASC&sqlfilters=" + URLEncoder.encode(filter, "UTF-8")
}

internal fun mergePaymentRange(
    cached: List<JSONObject>, fetched: List<JSONObject>, first: PaymentMonth, endExclusive: PaymentMonth,
): List<JSONObject> {
    val start = paymentMonthStart(first)
    val end = paymentMonthStart(endExclusive)
    val cachedById = cached.filter { it.optString("id").isNotBlank() }.associateBy { it.optString("id") }
    val cachedByRef = cached.filter { it.optString("ref").isNotBlank() && it.optString("facid").isNotBlank() }
        .associateBy { it.optString("ref") to it.optString("facid") }
    val merged = fetched.map { row ->
        val prior = cachedById[row.optString("id")] ?: cachedByRef[row.optString("ref") to row.optString("facid")]
        JSONObject(prior?.toString() ?: "{}").apply { row.keys().forEach { put(it, row.get(it)) } }
    }
    val ids = merged.mapNotNull { it.optString("id").takeIf(String::isNotBlank) }.toSet()
    val refs = merged.mapNotNull { it.optString("ref").takeIf(String::isNotBlank) }.toSet()
    return cached.filter { row ->
        val date = paymentMillis(row)
        (date == null || date < start || date >= end) &&
            row.optString("id").let { it.isBlank() || it !in ids } &&
            row.optString("ref").let { it.isBlank() || it !in refs }
    } + merged
}

fun paymentMonthLabel(month: PaymentMonth) = "${monthNames[month.month]} ${month.year}"

fun lastPaymentMonths(now: Date = Date()): List<PaymentMonth> {
    val cal = Calendar.getInstance().apply { time = now; set(Calendar.DAY_OF_MONTH, 1) }
    return List(12) { i ->
        val c = cal.clone() as Calendar
        c.add(Calendar.MONTH, -i)
        PaymentMonth(c.get(Calendar.YEAR), c.get(Calendar.MONTH))
    }
}

internal fun paymentMillis(row: JSONObject): Long? =
    sequenceOf(
        "datep",
        "datepaye",
        "date",
        "date_creation"
    ).firstNotNullOfOrNull { toMillis(row.opt(it)) }

fun paymentDate(row: JSONObject): String? {
    val millis = paymentMillis(row) ?: return null
    val c = Calendar.getInstance().apply { timeInMillis = millis }
    return String.format(Locale.US, "%02d/%02d/%d", c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1, c.get(Calendar.YEAR))
}

fun paymentAmountValue(row: JSONObject): Double? =
    row.txt("amount", "montant").toDoubleOrNull()?.takeIf { it.isFinite() }

fun paymentAmount(row: JSONObject): String =
    paymentAmountValue(row)?.let { String.format(Locale.US, "%.2f", it) } ?: ""

fun paymentType(row: JSONObject): String = row.txt("type_label", "type").ifEmpty { "_" }

internal fun hasPaymentTypeIdentifier(row: JSONObject): Boolean =
    row.txt("type", "type_code", "fk_paiement", "type_id").isNotEmpty()

internal fun paymentTypeLabel(row: JSONObject, types: List<JSONObject>): String? {
    val label = row.txt("type_label")
    if (label.isNotEmpty()) return label
    val code = row.txt("type", "type_code")
    val id = row.txt("fk_paiement", "type_id")
    val match = types.firstOrNull { type ->
        (code.isNotEmpty() && type.txt("code").equals(code, ignoreCase = true)) ||
            (id.isNotEmpty() && type.txt("id", "rowid") == id)
    }
    return match?.txt("label", "libelle", "name")?.takeIf { it.isNotEmpty() }
}

fun paymentNumber(row: JSONObject): String = row.txt("num_payment", "num_paiement", "num").ifEmpty { "_" }

data class PaymentDuplicate(val payment: JSONObject, val reasons: List<String>)

fun possiblePaymentDuplicates(
    payments: List<JSONObject>,
    customerId: String,
    paymentDateMillis: Long,
    number: String,
): List<PaymentDuplicate> {
    val zone = ZoneId.systemDefault()
    val targetDate = Instant.ofEpochMilli(paymentDateMillis).atZone(zone).toLocalDate()
    val targetNumber = number.trim()
    return payments.mapNotNull { payment ->
        val reasons = mutableListOf<String>()
        val existingNumber = paymentNumber(payment)
        if (existingNumber != "_" && existingNumber == targetNumber) {
            reasons += "This payment number has already been used."
        }
        val sameCustomer = customerId.isNotBlank() && payment.txt("socid") == customerId
        val existingDate = paymentMillis(payment)?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        if (sameCustomer && existingDate == targetDate) {
            reasons += "This customer already has a payment on this date."
        }
        if (sameCustomer && existingNumber != "_" && existingNumber == targetNumber) {
            reasons += "This customer already has a payment with this number."
        }
        reasons.takeIf { it.isNotEmpty() }?.let { PaymentDuplicate(payment, it) }
    }.sortedByDescending { paymentMillis(it.payment) ?: Long.MIN_VALUE }
}

fun totalPaymentAmount(rows: List<JSONObject>): Double = rows.sumOf { paymentAmountValue(it) ?: 0.0 }

internal fun invoicePaymentRows(data: Any, invoiceId: String, cached: List<JSONObject>): List<JSONObject> {
    if (data !is JSONArray) throw ApiException("Dolibarr returned an unexpected invoice payment list.")
    val byRef = cached.filter { it.txt("facid") == invoiceId && it.txt("ref").isNotEmpty() }
        .associateBy { it.txt("ref") }
    return (0 until data.length()).mapNotNull { index ->
        val row = data.optJSONObject(index) ?: throw ApiException("Dolibarr returned an invalid invoice payment.")
        val type = row.txt("typeline")
        val normalizedType = type.lowercase(Locale.US).replace("_", "").replace("-", "")
        val typeLabel = when (normalizedType) {
            "payment" -> null
            "creditnote" -> "Credit Note"
            "discount" -> "Discount"
            "deposit" -> "Deposit"
            "" -> null
            else -> throw ApiException("Dolibarr returned an unknown invoice payment type.")
        }
        if (paymentAmountValue(row) == null) throw ApiException("Dolibarr returned an invalid invoice payment amount.")
        val ref = row.txt("ref")
        val previous = byRef[ref]
        JSONObject(previous?.toString() ?: "{}").apply {
            row.keys().forEach { put(it, row.get(it)) }
            put("facid", invoiceId)
            typeLabel?.let { put("type_label", it) }
        }
    }
}

fun paymentsInMonth(rows: List<JSONObject>, month: PaymentMonth): List<JSONObject> = rows.filter { row ->
    val millis = paymentMillis(row) ?: return@filter false
    val c = Calendar.getInstance().apply { timeInMillis = millis }
    c.get(Calendar.YEAR) == month.year && c.get(Calendar.MONTH) == month.month
}

fun paymentCustomer(row: JSONObject): String =
    row.txt("customer_name").ifEmpty {
        val socid = row.txt("socid")
        if (socid.isEmpty()) "Customer unavailable" else "Customer $socid"
    }

fun paymentCustomerAddress(row: JSONObject): String =
    listOf(row.txt("customer_address"), row.txt("customer_town")).filter { it.isNotEmpty() }.joinToString(", ")

/** Adds customer details and invoice references, then sorts newest first. */
fun withPaymentRelations(payments: List<JSONObject>, clients: List<JSONObject>, invoices: List<JSONObject>): List<JSONObject> {
    val clientsById = clients.associateBy { it.txt("id") }
    val invoicesById = invoices.associateBy { it.txt("id") }
    return payments.map { payment ->
        val invoice = invoicesById[payment.txt("facid")]
        val socid = payment.txt("socid").ifEmpty { invoice?.txt("socid").orEmpty() }
        val client = clientsById[socid]
        if (client == null && invoice == null) payment else JSONObject(payment.toString()).apply {
            if (socid.isNotEmpty()) put("socid", socid)
            client?.let {
                put("customer_name", it.txt("name", "nom"))
                put("customer_address", it.txt("address"))
                put("customer_town", it.txt("town", "city"))
            }
            invoice?.txt("ref")?.takeIf { it.isNotEmpty() }?.let { put("invoice_ref", it) }
        }
    }.sortedWith(
        compareByDescending<JSONObject> { paymentMillis(it) }
            .thenByDescending { toMillis(it.opt("date_creation")) }
            .thenByDescending { if (paymentMillis(it) != null) it.txt("id").toLongOrNull() else null },
    )
}
