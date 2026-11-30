package za.co.smbi.dolirest

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.FETCH_PAGE_SIZE
import za.co.smbi.dolirest.workspace.activeThirdParty
import za.co.smbi.dolirest.workspace.forEachListPage
import za.co.smbi.dolirest.workspace.modifiedSinceQuery
import za.co.smbi.dolirest.workspace.syncQuery
import java.net.URLDecoder

class SyncFiltersTest {
    @Test
    fun incrementalQueriesIncludeModifiedDateAndActiveThirdPartyFilter() {
        val watermark = java.time.Instant.parse("2026-11-29T12:34:56Z").toEpochMilli()
        val clients = URLDecoder.decode(modifiedSinceQuery("thirdparties", watermark), "UTF-8")
        val invoices = URLDecoder.decode(modifiedSinceQuery("invoices", watermark), "UTF-8")
        assertTrue(clients.contains("(t.status:=:1) and (t.tms:>=:'2026-11-28 10:34:56')"))
        assertTrue(invoices.contains("(t.tms:>=:'2026-11-28 10:34:56')"))
        assertFalse(invoices.contains("t.status"))
    }

    @Test
    fun filteredEndpointsUseDolibarrDatabaseFields() {
        val filters = mapOf(
            "setup/dictionary/countries" to "(t.active:=:1)",
            "setup/dictionary/states" to "(t.active:=:1)",
            "products" to "(t.tosell:=:1)",
            "thirdparties" to "(t.status:=:1)",
        )
        filters.forEach { (endpoint, filter) ->
            assertTrue(URLDecoder.decode(syncQuery(endpoint), "UTF-8").contains("&sqlfilters=$filter"))
        }
        assertEquals("&sortfield=t.rowid&sortorder=ASC", syncQuery("invoices"))
    }

    @Test
    fun paginationPreservesFiltersAndCountry() {
        val queries = mutableListOf<String>()
        val lengths = mutableListOf<Int>()
        val query = syncQuery("setup/dictionary/states") + "&country=42"
        forEachListPage("setup/dictionary/states", query, fetch = { _, request ->
            queries.add(request)
            JSONArray().apply {
                repeat(if (queries.size == 1) FETCH_PAGE_SIZE else 1) {
                    put(
                        JSONObject()
                    )
                }
            }
        }) { lengths.add(it.length()) }
        assertEquals(listOf(FETCH_PAGE_SIZE, 1), lengths)
        assertEquals(listOf("?limit=1000&page=0$query", "?limit=1000&page=1$query"), queries)
    }

    @Test
    fun thirdPartyEmptyResultCanEndOnAnyPage() {
        val queries = mutableListOf<String>()
        val lengths = mutableListOf<Int>()
        forEachListPage("thirdparties", syncQuery("thirdparties"), true, fetch = { _, query ->
            queries.add(query)
            if (queries.size == 2) throw ApiException("No third parties found", 404)
            JSONArray().apply { repeat(FETCH_PAGE_SIZE) { put(JSONObject()) } }
        }) { lengths.add(it.length()) }
        assertEquals(listOf(FETCH_PAGE_SIZE), lengths)
        assertEquals(2, queries.size)
    }

    @Test
    fun errorsAreNotTreatedAsEmptyByDefault() {
        for (status in listOf(400, 403, 404, 503)) {
            try {
                forEachListPage("products", syncQuery("products"), fetch = { _, _ ->
                    throw ApiException("failure", status)
                }) { fail("Unexpected page") }
                fail("Expected API failure")
            } catch (e: ApiException) {
                assertEquals(status, e.status)
            }
        }
    }

    @Test
    fun refreshedInactiveThirdPartiesAreNotCached() {
        assertTrue(activeThirdParty(JSONObject("""{"status":"1"}""")))
        assertTrue(activeThirdParty(JSONObject("""{"status":true}""")))
        assertFalse(activeThirdParty(JSONObject("""{"status":"0"}""")))
        assertFalse(activeThirdParty(JSONObject("""{"statut":0}""")))
    }
}
