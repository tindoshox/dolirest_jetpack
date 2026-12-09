package za.co.smbi.dolirest.clients

import org.json.JSONObject

private fun JSONObject.str(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } ?: ""

private fun enabledPartyType(value: Any?): Boolean {
    if (value is Number) return value.toDouble() > 0
    return value?.toString()?.trim()?.lowercase() in setOf("1", "2", "3", "true")
}

fun isCustomer(row: JSONObject) = enabledPartyType(row.opt("client"))
fun isSupplier(row: JSONObject) = enabledPartyType(row.opt("fournisseur"))

fun clientName(row: JSONObject) = row.str("name", "nom").ifEmpty { "Unnamed" }

fun clientType(row: JSONObject): String = when {
    isCustomer(row) && isSupplier(row) -> "Customer · Supplier"
    isSupplier(row) -> "Supplier"
    else -> "Customer"
}

fun clientLocation(row: JSONObject): String =
    listOf(row.str("address"), row.str("town"), row.str("state", "state_code"), row.str("country"))
        .filter { it.isNotEmpty() }.joinToString(", ")

private val searchFields = listOf(
    "name", "nom", "name_alias", "phone", "tel", "fax", "phone_mobile", "mobile", "mobile_phone",
    "address", "address_line1", "address_line2", "address_line3", "town", "city",
)

fun matchesClientSearch(row: JSONObject, search: String, stateId: String): Boolean {
    val query = search.trim().lowercase()
    val matches = query.isEmpty() || searchFields.any { row.str(it).lowercase().contains(query) }
    val wanted = stateId.trim().lowercase()
    return matches && (wanted.isEmpty() || row.str("state_id").lowercase() == wanted)
}

enum class PartyFilter(val label: String) { Customers("Customers"), Suppliers("Suppliers"), All("All clients") }

fun filterClients(rows: List<JSONObject>, search: String, stateId: String, party: PartyFilter): List<JSONObject> =
    rows.filter { row ->
        matchesClientSearch(row, search, stateId) && when (party) {
            PartyFilter.Customers -> isCustomer(row)
            PartyFilter.Suppliers -> isSupplier(row)
            PartyFilter.All -> true
        }
    }.sortedWith(compareBy({ clientName(it).lowercase() }, { clientName(it) }, { it.str("id", "rowid") }))

data class StateOption(val id: String, val label: String)

fun stateOptions(rows: List<JSONObject>): List<StateOption> =
    rows.mapNotNull { row ->
        val id = row.str("id", "rowid")
        if (id.isEmpty()) null else StateOption(id, row.str("nom", "label", "name").ifEmpty { id })
    }.sortedBy { it.label.lowercase() }

fun clientDetailName(row: JSONObject) = row.str("name", "nom").ifEmpty { "Client" }

fun clientDetailType(row: JSONObject): String = when {
    isCustomer(row) && isSupplier(row) -> "Customer · Supplier"
    isSupplier(row) -> "Supplier"
    isCustomer(row) -> "Customer"
    else -> "Client"
}

/** Resolves a state/country name from a dictionary by id or code, falling back to the stored text. */
fun locationName(options: List<JSONObject>, id: String, code: String, name: String): String {
    val idText = id.trim()
    val codeText = code.trim()
    for (option in options) {
        val optionId = option.str("id", "rowid")
        val optionCode = option.str("code", "country_code")
        if ((idText.isNotEmpty() && idText == optionId) ||
            (codeText.isNotEmpty() && codeText.equals(optionCode, ignoreCase = true))
        ) {
            option.str("nom", "label", "name").takeIf { it.isNotEmpty() }?.let { return it }
        }
    }
    return name.trim().ifEmpty { codeText }
}

fun clientAddress(row: JSONObject): String =
    listOf(row.str("address"), row.str("town", "city")).filter { it.isNotEmpty() }.joinToString(", ")

fun clientField(row: JSONObject, vararg keys: String): String = row.str(*keys)

private fun relatedPartyId(row: JSONObject): String =
    row.str("socid", "fk_soc", "thirdparty_id", "fk_thirdparty", "thirdparty", "socid_id")

private fun normalizedId(value: String): String =
    value.trim().toLongOrNull()?.toString() ?: value.trim()

fun invoicesForClient(invoices: List<JSONObject>, id: String): List<JSONObject> {
    val wanted = normalizedId(id)
    if (wanted.isBlank()) return emptyList()
    return invoices.filter { normalizedId(relatedPartyId(it)) == wanted }
}

fun quotationStatusLabel(row: JSONObject): String = when (row.str("status", "statut", "fk_statut")) {
    "0" -> "Draft"
    "1" -> "Open"
    "2" -> "Signed"
    "3" -> "Not signed"
    "4" -> "Billed"
    else -> "Status unavailable"
}
