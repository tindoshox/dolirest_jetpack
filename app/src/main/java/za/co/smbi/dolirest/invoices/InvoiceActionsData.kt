package za.co.smbi.dolirest.invoices

import org.json.JSONObject
import za.co.smbi.dolirest.workspace.ApiException
import java.util.Base64
import java.util.Locale

/** Path Dolibarr's builddoc expects, relative to the invoice documents folder. */
fun invoiceDocumentPath(invoice: JSONObject): String {
    val ref = invoice.optString("ref").trim()
    if (ref.isEmpty()) throw ApiException("This invoice has no reference to locate its PDF.")
    val last = invoice.optString("last_main_doc").trim()
    val relative = (last.ifEmpty { "$ref/$ref.pdf" }).removePrefix("facture/")
    if (relative.startsWith("/") || relative.split("/").any { it == ".." }) {
        throw ApiException("Dolibarr returned an invalid invoice document path.")
    }
    return relative
}

fun pdfBytesFromResponse(text: String): ByteArray {
    val response = runCatching { JSONObject(text) }.getOrNull()
        ?: throw ApiException("Dolibarr returned an unexpected invoice PDF response.")
    if (response.optString("encoding") != "base64" || response.optString("content").isEmpty())
        throw ApiException("Dolibarr returned an unexpected invoice PDF response.")
    if (!response.optString("content-type").equals("application/pdf", true))
        throw ApiException("The document returned for this invoice PDF is not a PDF.")
    val bytes = try { Base64.getMimeDecoder().decode(response.getString("content")) }
    catch (e: IllegalArgumentException) { throw ApiException("Dolibarr returned an invalid invoice PDF.")
    }
    if (bytes.size < 5 || String(bytes, 0, 5, Charsets.US_ASCII) != "%PDF-") throw ApiException("Dolibarr returned an invalid invoice PDF.")
    return bytes
}

fun pdfFileName(invoice: JSONObject): String =
    invoice.optString("ref", "invoice").replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "invoice" }

fun validateAmount(text: String, outstanding: Double): String? {
    val amount = text.trim().toDoubleOrNull()
    if (amount == null || !amount.isFinite() || amount <= 0) return "Enter an amount greater than zero."
    if (amount > outstanding + 0.005) return "Amount exceeds the outstanding balance."
    return null
}

fun validatePaymentNumber(text: String): String? =
    if (text.trim().length < 4) "Enter payment number (at least 4 digits)." else null

/** [paymentDate] is formatted yyyy-MM-dd. */
fun paymentPayload(invoiceId: String, amount: String, paymentDate: String, typeId: String, accountId: String, number: String): JSONObject {
    val value = amount.trim().toDoubleOrNull()
    val type = typeId.toIntOrNull()
    val account = accountId.toIntOrNull()
    if (invoiceId.isBlank() || value == null || !value.isFinite() || value <= 0 || type == null || account == null || number.trim().length < 4) {
        throw ApiException("Enter a valid invoice, payment amount, payment type, bank account, and payment number.")
    }
    return JSONObject().apply {
        put("arrayofamounts", JSONObject().put(invoiceId.trim(), JSONObject()
            .put("amount", String.format(Locale.US, "%.2f", value)).put("multicurrency_amount", "")))
        put("datepaye", paymentDate)
        put("paymentid", type)
        put("closepaidinvoices", "yes")
        put("accountid", account)
        put("num_payment", number.trim())
        put("comment", "")
        put("chqemetteur", "")
        put("chqbank", "")
        put("ref_ext", "")
        put("accepthigherpayment", false)
    }
}

fun optionId(row: JSONObject): String? =
    (row.opt("id") ?: row.opt("rowid"))?.toString()?.takeIf { it.toIntOrNull() != null }

fun optionLabel(row: JSONObject): String {
    for (key in listOf("label", "libelle", "name", "nom", "ref", "code", "bank")) {
        val v = row.optString(key).trim()
        if (v.isNotEmpty() && v != "null") return v
    }
    return "Option ${optionId(row).orEmpty()}"
}

/** Saved default first, then a cash option (code LIQ or a label containing "cash"), then the first option. */
fun defaultOption(rows: List<JSONObject>, savedId: String?): JSONObject? =
    rows.firstOrNull { optionId(it) == savedId }
        ?: rows.firstOrNull { it.optString("code").equals("LIQ", true) || optionLabel(it).contains("cash", true) }
        ?: rows.firstOrNull()

/** Options to list: everything while the field still shows the chosen label, otherwise those containing the typed text. */
fun optionChoices(rows: List<JSONObject>, text: String): List<String> {
    val labels = rows.map(::optionLabel)
    val query = text.trim()
    return if (query.isEmpty() || labels.any { it.equals(query, true) }) labels else labels.filter { it.contains(query, true) }
}
