package za.co.smbi.dolirest

import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import java.util.Locale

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

fun paymentMonthStart(month: PaymentMonth): Long =
    Calendar.getInstance().apply { clear(); set(month.year, month.month, 1) }.timeInMillis

fun paymentMonthLabel(month: PaymentMonth) = "${monthNames[month.month]} ${month.year}"

fun lastPaymentMonths(now: Date = Date()): List<PaymentMonth> {
    val cal = Calendar.getInstance().apply { time = now; set(Calendar.DAY_OF_MONTH, 1) }
    return List(12) { i ->
        val c = cal.clone() as Calendar
        c.add(Calendar.MONTH, -i)
        PaymentMonth(c.get(Calendar.YEAR), c.get(Calendar.MONTH))
    }
}

internal fun paymentMillis(row: JSONObject) =
    toMillis(row.opt("datep") ?: row.opt("date") ?: row.opt("date_creation"))

fun paymentDate(row: JSONObject): String? {
    val millis = paymentMillis(row) ?: return null
    val c = Calendar.getInstance().apply { timeInMillis = millis }
    return String.format(Locale.US, "%02d/%02d/%d", c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1, c.get(Calendar.YEAR))
}

fun paymentAmountValue(row: JSONObject): Double? =
    row.txt("amount", "montant").toDoubleOrNull()?.takeIf { it.isFinite() }

fun paymentAmount(row: JSONObject): String =
    paymentAmountValue(row)?.let { String.format(Locale.US, "%.2f", it) } ?: ""

fun paymentType(row: JSONObject): String = row.txt("type_label").ifEmpty { "_" }

fun paymentNumber(row: JSONObject): String = row.txt("num_payment", "num_paiement").ifEmpty { "_" }

fun totalPaymentAmount(rows: List<JSONObject>): Double = rows.sumOf { paymentAmountValue(it) ?: 0.0 }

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

/** Adds customer names and invoice references, then sorts newest first, like the original repository. */
fun withPaymentRelations(payments: List<JSONObject>, clients: List<JSONObject>, invoices: List<JSONObject>): List<JSONObject> {
    val names = clients.associate { it.txt("id") to it.txt("name", "nom") }
    val refs = invoices.associate { it.txt("id") to it.txt("ref") }
    return payments.map { payment ->
        val name = names[payment.txt("socid")].orEmpty()
        val ref = refs[payment.txt("facid")].orEmpty()
        if (name.isEmpty() && ref.isEmpty()) payment else JSONObject(payment.toString()).apply {
            if (name.isNotEmpty()) put("customer_name", name)
            if (ref.isNotEmpty()) put("invoice_ref", ref)
        }
    }.sortedWith { a, b ->
        val l = paymentMillis(a); val r = paymentMillis(b)
        when {
            l == null -> if (r == null) 0 else 1
            r == null -> -1
            else -> r.compareTo(l)
        }
    }
}
