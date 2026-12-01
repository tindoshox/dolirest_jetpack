package za.co.smbi.dolirest.clients

import org.json.JSONObject
import kotlin.math.ceil
import java.text.Normalizer
import java.util.Locale

private fun JSONObject.str(vararg keys: String): String =
    keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } ?: ""

enum class PartyKind(val label: String) {
    Customer("Customer"), Supplier("Supplier"), Both("Customer and supplier")
}

data class ClientDraft(
    val name: String = "",
    val address: String = "",
    val town: String = "",
    val countryId: String = "",
    val stateId: String = "",
    val phone: String = "",
    val mobile: String = "",
    val fax: String = "",
    val email: String = "",
    val kind: PartyKind = PartyKind.Customer,
)

fun validateClientName(name: String): String? = if (name.isBlank()) "Client name is required." else null

fun validateClientEmail(email: String): String? =
    if (email.isBlank() || Regex("^[^@]+@[^@]+\\.[^@]+$").matches(email.trim())) null else "Enter a valid email address."

data class ClientDuplicate(val client: JSONObject, val reasons: List<String>)

private fun normalizedClientName(name: String): String =
    Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .filter(Char::isLetterOrDigit)

private fun clientNameEditDistance(left: String, right: String): Int {
    var previous = IntArray(right.length + 1) { it }
    for (i in left.indices) {
        val current = IntArray(right.length + 1)
        current[0] = i + 1
        for (j in right.indices) {
            val cost = if (left[i] == right[j]) 0 else 1
            current[j + 1] = minOf(current[j] + 1, previous[j + 1] + 1, previous[j] + cost)
        }
        previous = current
    }
    return previous.last()
}

private fun similarClientName(left: String, right: String): Boolean {
    val a = normalizedClientName(left)
    val b = normalizedClientName(right)
    if (a.isEmpty() || b.isEmpty() || a == b) return false
    val longest = maxOf(a.length, b.length)
    if (longest < 8) return false
    val maxDistance = if (longest >= 16) 2 else 1
    if (kotlin.math.abs(a.length - b.length) > maxDistance) return false
    val distance = clientNameEditDistance(a, b)
    return distance <= maxDistance && 1.0 - distance.toDouble() / longest >= 0.88
}

private fun normalizedPhone(value: String): String = value.filter(Char::isDigit)

fun possibleClientDuplicates(rows: List<JSONObject>, draft: ClientDraft): List<ClientDuplicate> {
    val name = draft.name.trim()
    val normalizedName = normalizedClientName(name)
    val email = draft.email.trim().lowercase(Locale.ROOT)
    val phones = setOf(draft.phone, draft.mobile).map(::normalizedPhone)
        .filter { it.length >= 7 }.toSet()
    return rows.mapNotNull { client ->
        val existingName = client.str("name", "nom")
        val existingNormalizedName = normalizedClientName(existingName)
        val exactName = normalizedName.isNotEmpty() && normalizedName == existingNormalizedName
        val similarName = !exactName && similarClientName(name, existingName)
        val existingEmail = client.str("email").lowercase(Locale.ROOT)
        val sameEmail = email.isNotEmpty() && email == existingEmail
        val existingPhones = listOf("phone", "tel", "phone_mobile", "mobile", "mobile_phone")
            .map { normalizedPhone(client.str(it)) }.filter { it.length >= 7 }.toSet()
        val samePhone = phones.any { it in existingPhones }
        val reasons = buildList {
            if (exactName) add("The client name matches an existing record.")
            else if (similarName) add("The client name is very similar to an existing record.")
            if (sameEmail) add("The email address matches an existing record.")
            if (samePhone) add("A phone number matches an existing record.")
        }
        reasons.takeIf { it.isNotEmpty() }?.let { ClientDuplicate(client, it) }
    }.sortedByDescending { it.reasons.size }
}

fun clientPayload(draft: ClientDraft): JSONObject = JSONObject().apply {
    put("name", draft.name.trim())
    put("address", draft.address.trim())
    put("town", draft.town.trim())
    put("state_id", draft.stateId.toIntOrNull() ?: draft.stateId.ifEmpty { null } ?: JSONObject.NULL)
    put("country_id", draft.countryId.toIntOrNull() ?: draft.countryId.ifEmpty { null } ?: JSONObject.NULL)
    put("phone", draft.phone.trim())
    put("phone_mobile", draft.mobile.trim())
    put("fax", draft.fax.trim())
    put("email", draft.email.trim())
    put("client", if (draft.kind == PartyKind.Supplier) 0 else 1)
    put("fournisseur", if (draft.kind == PartyKind.Customer) 0 else 1)
}

fun dictionaryLabel(row: JSONObject): String = row.str("nom", "label", "name", "id")

fun sortedDictionary(rows: List<JSONObject>): List<JSONObject> = rows.sortedBy { dictionaryLabel(it).lowercase() }

/** States that belong to the chosen country; all states when no country is chosen. */
fun statesForCountry(states: List<JSONObject>, countries: List<JSONObject>, countryId: String): List<JSONObject> {
    val sorted = sortedDictionary(states)
    val selected = countryId.trim().lowercase()
    if (selected.isEmpty()) return sorted
    val code = countries.firstOrNull { c ->
        c.str("id", "rowid").lowercase() == selected || c.str("code", "country_code").lowercase() == selected
    }?.str("code", "country_code")?.lowercase().orEmpty()
    return sorted.filter { state ->
        val stateCountry = state.str("fk_pays", "country_id", "country").lowercase()
        val stateCode = state.str("country_code").lowercase()
        (stateCountry.isNotEmpty() && stateCountry == selected) ||
            (code.isNotEmpty() && (stateCode == code || stateCountry == code))
    }
}

/** Resolves an id or code to the country's id, or null when unknown. */
fun resolveCountryId(countries: List<JSONObject>, idOrCode: String): String? {
    val target = idOrCode.trim().lowercase()
    if (target.isEmpty()) return null
    return countries.firstOrNull {
        it.str("id", "rowid").lowercase() == target || it.str("code", "country_code").lowercase() == target
    }?.str("id", "rowid")?.ifEmpty { null }
}

private fun normalizeLocation(value: String) = value.trim().lowercase().replace(Regex("\\s+"), " ")

private fun editDistance(left: String, right: String): Int {
    var previous = IntArray(right.length + 1) { it }
    for (i in left.indices) {
        val current = IntArray(right.length + 1)
        current[0] = i + 1
        for (j in right.indices) {
            val cost = if (left[i] == right[j]) 0 else 1
            current[j + 1] = minOf(current[j] + 1, previous[j + 1] + 1, previous[j] + cost)
        }
        previous = current
    }
    return previous.last()
}

fun isSimilarLocationValue(query: String, candidate: String): Boolean {
    val q = normalizeLocation(query)
    val c = normalizeLocation(candidate)
    return !(q.length < 4 || c.length < 4 || q == c) && editDistance(q, c) <= ceil(q.length / 5.0).toInt().coerceIn(1, 3)
}

fun suggestLocationValues(query: String, values: Collection<String>): List<String> {
    val q = normalizeLocation(query)
    if (q.isEmpty()) return emptyList()
    val candidates = values.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val direct = candidates.filter { normalizeLocation(it).contains(q) }.sortedWith { l, r ->
        val ls = normalizeLocation(l).startsWith(q)
        val rs = normalizeLocation(r).startsWith(q)
        if (ls != rs) (if (ls) -1 else 1) else l.compareTo(r)
    }
    val similar = candidates.filter { isSimilarLocationValue(q, it) && it !in direct }
        .sortedWith(compareBy({ editDistance(q, normalizeLocation(it)) }, { it }))
    return (direct + similar).take(8)
}

fun partyText(row: JSONObject, vararg keys: String): String = row.str(*keys)

fun partyKindOf(row: JSONObject): PartyKind {
    val customer = row.str("client").let { it.isNotEmpty() && it != "0" }
    val supplier = row.str("fournisseur").let { it.isNotEmpty() && it != "0" }
    return when {
        customer && supplier -> PartyKind.Both
        supplier -> PartyKind.Supplier
        else -> PartyKind.Customer
    }
}
