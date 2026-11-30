package za.co.smbi.dolirest.invoices

import org.json.JSONArray
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.clients.isCustomer
import java.time.Instant
import java.time.ZoneId

internal fun isFutureDate(millis: Long, now: Long = System.currentTimeMillis()): Boolean {
    val zone = ZoneId.systemDefault()
    return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        .isAfter(Instant.ofEpochMilli(now).atZone(zone).toLocalDate())
}

private fun JSONObject.v(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } ?: ""

/** One editable invoice line. [type] is 0 for a product and 1 for a service, used for free-text lines. */
data class InvoiceLineDraft(
    val key: Long,
    val product: JSONObject? = null,
    val productText: String = "",
    val description: String = "",
    val quantity: String = "1",
    val price: String = "",
    val tax: String = "0",
    val type: Int = 0,
)

fun customerLabel(customer: JSONObject): String =
    customer.v("name", "nom").ifEmpty { "Customer ${customer.v("id")}" }

fun productLabel(product: JSONObject): String {
    val ref = product.v("ref")
    val label = product.v("label", "name")
    return when {
        ref.isEmpty() -> label.ifEmpty { "Product" }
        label.isEmpty() -> ref
        else -> "$ref · $label"
    }
}

fun eligibleCustomers(rows: List<JSONObject>): List<JSONObject> =
    rows.filter { isCustomer(it) }.sortedBy { customerLabel(it).lowercase() }

fun eligibleProducts(rows: List<JSONObject>): List<JSONObject> =
    rows.filter {
        val status = it.opt("status") ?: it.opt("status_sell")
        status == null || status == JSONObject.NULL || status.toString() == "1" || status == true
    }.sortedBy { productLabel(it).lowercase() }

private fun number(text: String) = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }

fun validateQuantity(text: String) = if ((number(text) ?: 0.0) > 0) null else "Invalid qty"
fun validatePrice(text: String) = if ((number(text) ?: -1.0) >= 0) null else "Invalid price"
fun validateTax(text: String) = if ((number(text) ?: -1.0) >= 0) null else "Invalid tax"
fun validateDescription(text: String) = if (text.isBlank()) "Enter a description." else null

fun lineErrors(line: InvoiceLineDraft): Boolean =
    validateDescription(line.description) != null || validateQuantity(line.quantity) != null ||
        validatePrice(line.price) != null || validateTax(line.tax) != null

fun estimatedTotal(lines: List<InvoiceLineDraft>): Double = lines.sumOf { line ->
    (number(line.price) ?: 0.0) * (number(line.quantity) ?: 0.0) * (1 + (number(line.tax) ?: 0.0) / 100)
}

/** Fills the line from a catalogue product, like the original form. */
fun applyProduct(line: InvoiceLineDraft, product: JSONObject): InvoiceLineDraft = line.copy(
    product = product,
    productText = productLabel(product),
    description = product.v("label", "name", "ref"),
    price = product.v("price"),
    tax = product.v("tva_tx").ifEmpty { "0" },
)

fun invoiceLinePayload(line: InvoiceLineDraft): JSONObject {
    val description = line.description.trim()
    val productId = line.product?.v("id")?.toIntOrNull()
    return JSONObject().apply {
        put("desc", description)
        put("description", description)
        put("subprice", line.price.trim().toDouble())
        put("qty", line.quantity.trim().toDouble())
        put("tva_tx", line.tax.trim().toDouble())
        put("product_type", if (line.product != null) line.product.v("type").toIntOrNull() ?: 1 else line.type)
        if (productId != null) put("fk_product", productId)
    }
}

/** Epoch seconds, as Dolibarr expects. Throws when the form data is not valid. */
fun invoiceDraftPayload(customerId: String, invoiceMillis: Long, dueMillis: Long, reference: String, lines: List<JSONObject>): JSONObject {
    val socid = customerId.trim().toIntOrNull()
    if (socid == null || socid <= 0 || dueMillis < invoiceMillis || lines.isEmpty()) {
        throw ApiException("Choose a customer, valid dates, and at least one invoice line.")
    }
    return JSONObject().apply {
        put("socid", socid)
        put("date", invoiceMillis / 1000)
        put("date_lim_reglement", dueMillis / 1000)
        put("type", 0)
        put("ref_customer", reference.trim())
        put("lines", JSONArray(lines.map { it }))
    }
}

/** The single default warehouse shared by all chosen products, or null when there isn't exactly one. */
fun preferredWarehouse(lines: List<InvoiceLineDraft>): Int? =
    lines.mapNotNull { it.product?.v("fk_default_warehouse")?.toIntOrNull()?.takeIf { id -> id > 0 } }.toSet().singleOrNull()

fun needsWarehouse(payload: JSONObject): Boolean {
    val lines = payload.optJSONArray("lines") ?: return false
    return (0 until lines.length()).any { lines.optJSONObject(it)?.has("fk_product") == true }
}

fun warehouseLabels(rows: List<JSONObject>): List<Pair<Int, String>> = rows.mapNotNull { row ->
    val id = row.v("id", "rowid").toIntOrNull() ?: return@mapNotNull null
    id to row.v("label", "ref", "lieu").ifEmpty { "Warehouse $id" }
}

/** Dolibarr returns the new id as a bare number, a string or an object. */
fun recordIdFromResponse(text: String): String? {
    val trimmed = text.trim().trim('"')
    if (trimmed.toIntOrNull() != null) return trimmed
    return runCatching {
        val obj = JSONObject(trimmed)
        (obj.opt("id") ?: obj.opt("rowid") ?: obj.optJSONObject("data")?.opt("id"))?.toString()?.trim()?.takeIf { it.toIntOrNull() != null }
    }.getOrNull()
}
