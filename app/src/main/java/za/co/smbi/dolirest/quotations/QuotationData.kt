package za.co.smbi.dolirest.quotations

import org.json.JSONArray
import org.json.JSONObject
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.dashboard.toMillis
import za.co.smbi.dolirest.reports.reportDateText

private fun JSONObject.txt(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } ?: ""

enum class QuotationFilter(val label: String) { All("All"), Draft("Draft"), Open("Open"), Signed("Signed"), Closed("Closed") }

fun quotationStatus(row: JSONObject): String = row.txt("status", "statut")

fun quotationTotal(row: JSONObject): Double = row.txt("total_ttc", "total").toDoubleOrNull() ?: 0.0

fun quotationBelongsToSupplier(row: JSONObject, supplierIds: Set<String>): Boolean {
    val relatedId = row.txt("socid", "fk_soc", "thirdparty_id", "fk_thirdparty", "thirdparty")
    val normalized = relatedId.toLongOrNull()?.toString() ?: relatedId
    return normalized in supplierIds
}

fun filterQuotations(rows: List<JSONObject>, search: String, filter: QuotationFilter): List<JSONObject> {
    val term = search.trim().lowercase()
    return rows.filter { row ->
        val status = quotationStatus(row)
        val statusOk = when (filter) {
            QuotationFilter.All -> true
            QuotationFilter.Draft -> status == "0"
            QuotationFilter.Open -> status == "1"
            QuotationFilter.Signed -> status == "2"
            QuotationFilter.Closed -> status == "3" || status == "4"
        }
        statusOk && (term.isEmpty() || listOf("ref", "ref_client", "thirdparty_name", "socname").any { row.txt(it).lowercase().contains(term) })
    }
}

fun sortQuotationsByDate(rows: List<JSONObject>): List<JSONObject> =
    rows.withIndex().sortedWith(compareBy(
        { toMillis(
            it.value.opt("date_creation") ?: it.value.opt("datec") ?: it.value.opt("date")
        ) == null },
        { -(toMillis(it.value.opt("date_creation") ?: it.value.opt("datec") ?: it.value.opt("date"))
            ?: 0L) },
        { it.index },
    )).map { it.value }

fun quotationDocumentPath(quotation: JSONObject): String {
    val ref = quotation.txt("ref")
    if (ref.isEmpty() || ref.startsWith("/") || ref.contains("..")) throw ApiException("The quotation reference is missing or invalid.")
    return "$ref/$ref.pdf"
}

/** Dates are yyyy-MM-dd, which is what the original app sends for quotations. */
fun quotationDraftPayload(customerId: String, dateMillis: Long, validUntilMillis: Long, reference: String, lines: List<JSONObject>): JSONObject {
    val socid = customerId.trim().toIntOrNull()
    if (socid == null || socid <= 0 || lines.isEmpty()) {
        throw ApiException("Select a valid customer and add at least one line item to create a quotation draft.")
    }
    return JSONObject().apply {
        put("socid", socid)
        put("date", reportDateText(dateMillis))
        put("fin_validite", reportDateText(validUntilMillis))
        put("ref_client", reference.trim())
        put("lines", JSONArray(lines))
    }
}
