package za.co.smbi.dolirest.invoices

import org.json.JSONObject
import za.co.smbi.dolirest.dashboard.invoiceStatus
import za.co.smbi.dolirest.dashboard.invoiceStatusLabel
import za.co.smbi.dolirest.dashboard.isOverdue
import za.co.smbi.dolirest.dashboard.toMillis
import za.co.smbi.dolirest.payments.totalPaymentAmount
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Calendar

private fun JSONObject.txt(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } ?: ""

enum class InvoiceFilter(val label: String) { Open("Open"), Paid("Paid"), Draft("Draft"), All("All") }

/** Adds the client's name, address and town to each invoice, like the original repository does. */
fun withCustomerNames(invoices: List<JSONObject>, clients: List<JSONObject>): List<JSONObject> {
    val byId = clients.associateBy { it.txt("id") }
    return invoices.map { invoice ->
        val client = byId[invoice.txt("socid")] ?: return@map invoice
        JSONObject(invoice.toString()).apply {
            put("thirdparty_name", client.txt("name", "nom"))
            put("thirdparty_address", client.txt("address"))
            put("thirdparty_town", client.txt("town", "city"))
        }
    }
}

internal fun invoiceDueMillis(row: JSONObject): Long? =
    sequenceOf(
        "date_lim_reglement",
        "date_limite",
        "duedate"
    ).firstNotNullOfOrNull { toMillis(row.opt(it)) }

private fun sameLocalDay(first: Long, second: Long): Boolean {
    val a = Calendar.getInstance().apply { timeInMillis = first }
    val b = Calendar.getInstance().apply { timeInMillis = second }
    return a.get(Calendar.ERA) == b.get(Calendar.ERA) && a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
}

fun filterInvoices(rows: List<JSONObject>, search: String, filter: InvoiceFilter, dueDate: Long? = null): List<JSONObject> {
    val query = search.trim().lowercase()
    return rows.filter { row ->
        val reference = row.txt("ref").lowercase()
        val customer = row.txt("thirdparty_name", "socid").lowercase()
        val status = invoiceStatus(row)
        val statusOk = when (filter) {
            InvoiceFilter.All -> true
            InvoiceFilter.Draft -> status == "0"
            InvoiceFilter.Paid -> status == "2"
            InvoiceFilter.Open -> status == "1"
        }
        val dueOk = filter != InvoiceFilter.Open || dueDate == null ||
            invoiceDueMillis(row)?.let { sameLocalDay(it, dueDate) } == true
        statusOk && dueOk && (reference.contains(query) || customer.contains(query))
    }
}

fun invoiceBadgeStatus(row: JSONObject): String =
    if (invoiceStatus(row) == "1" && isOverdue(row)) "overdue" else invoiceStatus(row)

fun invoiceBadgeLabel(row: JSONObject): String =
    if (invoiceStatus(row) == "1" && isOverdue(row)) "Overdue" else invoiceStatusLabel(row)

fun formattedInvoiceDueDate(row: JSONObject): String {
    val millis = invoiceDueMillis(row) ?: return ""
    return SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(millis))
}

fun invoiceClientAddress(row: JSONObject): String =
    listOf(row.txt("thirdparty_address"), row.txt("thirdparty_town")).filter { it.isNotEmpty() }.joinToString(", ")

fun invoiceListTitle(row: JSONObject, lines: List<JSONObject>?, showProduct: Boolean): String {
    val ref = row.txt("ref").ifEmpty { "Invoice" }
    val description = if (showProduct && invoiceStatus(row) == "1") {
        lines?.firstOrNull()?.txt("desc", "description", "libelle", "label").orEmpty()
    } else ""
    if (description.isEmpty()) return ref
    val end = description.offsetByCodePoints(0, minOf(8, description.codePointCount(0, description.length)))
    return "$ref (${description.substring(0, end)})"
}

fun invoiceRemaining(row: JSONObject): String =
    row.txt("remaintopay").toDoubleOrNull()?.let { String.format(Locale.US, "%.2f", it) } ?: "—"

fun invoiceTotalValue(row: JSONObject): Double = row.txt("total_ttc", "total").toDoubleOrNull() ?: 0.0

fun invoicePaidValue(row: JSONObject): Double? = row.txt("totalpaid").toDoubleOrNull()?.takeIf { it.isFinite() }

fun paymentsForInvoice(invoice: JSONObject, payments: List<JSONObject>): List<JSONObject> {
    val id = invoice.txt("id")
    return if (id.isEmpty()) emptyList() else payments.filter { it.txt("facid") == id }
}

fun invoiceOutstanding(invoice: JSONObject, payments: List<JSONObject>): Double {
    val remaining = invoice.txt("remaintopay").toDoubleOrNull()
    if (remaining != null && remaining.isFinite()) return remaining.coerceAtLeast(0.0)
    val paid = invoicePaidValue(invoice)
    if (paid != null) return (invoiceTotalValue(invoice) - paid).coerceAtLeast(0.0)
    return (invoiceTotalValue(invoice) - totalPaymentAmount(
        paymentsForInvoice(invoice, payments)
    )).coerceAtLeast(0.0)
}

data class PayableInvoice(val invoice: JSONObject, val outstanding: Double)

fun payableInvoices(
    invoices: List<JSONObject>,
    payments: List<JSONObject>,
    pendingPayments: List<JSONObject> = emptyList(),
): List<PayableInvoice> {
    val pendingInvoiceIds = pendingPayments.map { it.optString("invoice_id") }.toSet()
    return invoices.mapNotNull { invoice ->
        if (invoiceStatus(invoice) != "1" || invoice.optString("id") in pendingInvoiceIds) return@mapNotNull null
        val outstanding = invoiceOutstanding(invoice, payments)
        if (outstanding <= 0.005) null else PayableInvoice(invoice, outstanding)
    }
}

private fun formatDate(millis: Long?): String =
    millis?.let { SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(it)) } ?: ""

fun formattedInvoiceDate(row: JSONObject): String =
    formatDate(toMillis(row.opt("date") ?: row.opt("date_creation") ?: row.opt("datec")))

fun money(value: Double): String = String.format(Locale.US, "%.2f", value)

data class InvoiceLineView(val title: String, val detail: String, val total: String)

fun invoiceLineView(line: JSONObject): InvoiceLineView {
    val description = line.txt("desc", "description", "libelle", "label")
    val productRef = line.txt("product_ref", "ref")
    val productLabel = line.txt("product_label")
    val qty = line.txt("qty", "quantity").toDoubleOrNull() ?: 1.0
    val price = line.txt("subprice", "price").toDoubleOrNull() ?: 0.0
    val total = line.txt("total_ttc", "total_ht").toDoubleOrNull() ?: (price * qty)
    val tax = line.txt("tva_tx").toDoubleOrNull() ?: 0.0
    val title = description.ifEmpty { productLabel.ifEmpty { productRef.ifEmpty { "Line item" } } }
    val parts = mutableListOf<String>()
    if (productRef.isNotEmpty() && productRef != title) parts += productRef
    if (productLabel.isNotEmpty() && productLabel != title) parts += productLabel
    val qtyText = if (qty % 1.0 == 0.0) qty.toLong().toString() else qty.toString()
    parts += "Qty: $qtyText × ${money(price)}" + if (tax > 0) " (+${String.format(Locale.US, "%.0f", tax)}% tax)" else ""
    return InvoiceLineView(title, parts.joinToString(" · "), money(total))
}
