package za.co.smbi.dolirest.workspace

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal const val FETCH_PAGE_SIZE = 1000

internal fun modifiedSinceQuery(endpoint: String, watermark: Long): String {
    require(endpoint == "thirdparties" || endpoint == "invoices")
    val since = Instant.ofEpochMilli((watermark - 26 * 60 * 60 * 1000L).coerceAtLeast(0))
    val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneOffset.UTC).format(since)
    val modified = "(t.tms:>=:'$date')"
    val filter = if (endpoint == "thirdparties") "(t.status:=:1) and $modified" else modified
    return "&sortfield=t.rowid&sortorder=ASC&sqlfilters=" + URLEncoder.encode(filter, "UTF-8")
}

internal fun syncQuery(endpoint: String): String {
    val field = when (endpoint) {
        "setup/dictionary/countries", "setup/dictionary/states" -> "active"
        "products" -> "tosell"
        "thirdparties" -> "status"
        else -> return "&sortfield=t.rowid&sortorder=ASC"
    }
    val sort = if (endpoint == "setup/dictionary/countries") "label" else "t.rowid"
    val filter = URLEncoder.encode("(t.$field:=:1)", "UTF-8")
    return "&sortfield=$sort&sortorder=ASC&sqlfilters=$filter"
}

internal fun activeThirdParty(row: JSONObject): Boolean {
    val status = row.opt("status") ?: row.opt("statut")
    return status == null || status == JSONObject.NULL || status.toString() == "1" || status == true
}

internal fun forEachListPage(
    endpoint: String,
    extraQuery: String,
    emptyOnNotFound: Boolean = false,
    fetch: (String, String) -> Any,
    onPage: (JSONArray) -> Unit,
) {
    var page = 0
    while (true) {
        val data = try {
            fetch(endpoint, "?limit=$FETCH_PAGE_SIZE&page=$page$extraQuery")
        } catch (e: ApiException) {
            if (emptyOnNotFound && e.status == 404) return
            throw e
        }
        if (data !is JSONArray) throw ApiException("Dolibarr returned an unexpected list.")
        onPage(data)
        if (data.length() < FETCH_PAGE_SIZE) return
        page++
    }
}
