package za.co.smbi.dolirest.invoices

import org.json.JSONObject
import kotlinx.coroutines.CancellationException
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

enum class CreditReturnStage(val label: String) {
    Create("create the credit note"),
    Validate("validate the credit note"),
    MarkAvailable("mark the credit as available"),
    FetchDiscount("load the available credit"),
    ApplyDiscount("apply the credit to the invoice"),
    SetPaid("mark the invoice as paid"),
}

class CreditReturnException(
    val stage: CreditReturnStage,
    val creditNoteId: String?,
    cause: Exception,
) : Exception(cause.message ?: "The request failed.", cause)

fun creditNotePayload(invoice: JSONObject, firstLine: JSONObject, amount: Double): JSONObject {
    val invoiceId = invoice.optString("id").trim()
    val customerId = invoice.optString("socid").trim()
    if (invoiceId.toLongOrNull()?.let { it > 0 } != true || customerId.toLongOrNull()?.let { it > 0 } != true ||
        !amount.isFinite() || amount <= 0
    ) throw ApiException("A valid customer invoice and outstanding balance are required to create a credit note.")

    val line = JSONObject()
        .put("qty", "1")
        .put("subprice", amount.toString())
    listOf("fk_product", "desc", "description", "fk_product_type").forEach { key ->
        firstLine.opt(key)?.takeUnless { it == JSONObject.NULL }?.let { line.put(key, it) }
    }
    val credit = JSONObject()
        .put("fk_facture_source", invoiceId)
        .put("socid", customerId)
        .put("type", "2")
        .put("lines", org.json.JSONArray().put(line))
    invoice.opt("ref_customer")?.takeUnless { it == JSONObject.NULL }?.let { credit.put("ref_customer", it) }
    return credit
}

/** Performs the same credit-note workflow as the Flutter client and stops on the first failed step. */
fun performInvoiceReturn(
    invoice: JSONObject,
    firstLine: JSONObject,
    amount: Double,
    send: (String, String, JSONObject) -> String,
    get: (String) -> Any,
    existingCreditNoteId: String? = null,
    startAt: CreditReturnStage = CreditReturnStage.Create,
): String {
    val payload = if (existingCreditNoteId == null) creditNotePayload(invoice, firstLine, amount) else null
    var stage = if (existingCreditNoteId == null) CreditReturnStage.Create else startAt
    var creditNoteId = existingCreditNoteId
    try {
        if (creditNoteId == null) {
            creditNoteId = recordIdFromResponse(send("POST", "invoices", requireNotNull(payload)))
                ?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true }
                ?: throw ApiException("Dolibarr created a credit note but did not return its ID.")
        }
        if (stage.ordinal <= CreditReturnStage.Validate.ordinal) {
            stage = CreditReturnStage.Validate
            send("POST", "invoices/$creditNoteId/validate", JSONObject().put("idwarehouse", 1).put("notrigger", 0))
        }
        if (stage.ordinal <= CreditReturnStage.MarkAvailable.ordinal) {
            stage = CreditReturnStage.MarkAvailable
            send("POST", "invoices/$creditNoteId/markAsCreditAvailable", JSONObject())
        }
        var discountId: String? = null
        if (stage.ordinal <= CreditReturnStage.FetchDiscount.ordinal ||
            stage == CreditReturnStage.ApplyDiscount
        ) {
            stage = CreditReturnStage.FetchDiscount
            val discount = get("invoices/$creditNoteId/discount") as? JSONObject
                ?: throw ApiException("Dolibarr returned an unexpected available credit.")
            discountId = discount.opt("id")?.toString()?.trim()
                ?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true }
                ?: throw ApiException("Dolibarr returned available credit without a valid ID.")
        }
        if (stage.ordinal <= CreditReturnStage.ApplyDiscount.ordinal) {
            stage = CreditReturnStage.ApplyDiscount
            send("POST", "invoices/${invoice.optString("id")}/usecreditnote/${requireNotNull(discountId)}", JSONObject())
        }
        if (stage.ordinal <= CreditReturnStage.SetPaid.ordinal) {
            stage = CreditReturnStage.SetPaid
            send("POST", "invoices/${invoice.optString("id")}/settopaid", JSONObject())
        }
        return creditNoteId
    } catch (e: CancellationException) {
        throw e
    } catch (e: CreditReturnException) {
        throw e
    } catch (e: Exception) {
        throw CreditReturnException(stage, creditNoteId, e)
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
