package za.co.smbi.dolirest

import android.content.Context
import android.util.Log
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** File-backed snapshot of the last successful sync, kept in app-private storage. */
class OfflineCache(context: Context) {
    private val dir = File(context.filesDir, "offline").apply { mkdirs() }

    private fun file(key: String) = File(dir, "$key.json")

    /** Streams rows from disk; each row only holds top-level scalar fields. */
    fun readRows(key: String): List<JSONObject>? = runCatching {
        val f = file(key)
        if (!f.exists()) return null
        val result = ArrayList<JSONObject>()
        JsonReader(f.bufferedReader()).use { reader ->
            reader.beginArray()
            while (reader.hasNext()) {
                val row = JSONObject()
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    when (reader.peek()) {
                        JsonToken.STRING -> row.put(name, reader.nextString())
                        JsonToken.NUMBER -> row.put(name, reader.nextString())
                        JsonToken.BOOLEAN -> row.put(name, reader.nextBoolean())
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                result.add(row)
            }
            reader.endArray()
        }
        result
    }.getOrNull()

    fun readObject(key: String): JSONObject? = runCatching {
        file(key).takeIf { it.exists() }?.let { JSONObject(it.readText()) }
    }.getOrNull()

    fun readModules(): List<String>? = readObject("modules")?.optJSONArray("names")?.let { a ->
        (0 until a.length()).map { a.getString(it) }
    }

    fun lastSynced(): Long? = readObject("meta")?.optLong("lastSynced")?.takeIf { it > 0 }

    /** Writes into temporary files and only swaps them in on [commit], so a failed sync keeps the old data. */
    inner class Session {
        private val staged = mutableListOf<String>()

        private fun tmp(key: String) = File(dir, "$key.tmp").also { staged.add(key) }

        fun writeRows(key: String, source: ((JSONArray) -> Unit) -> Unit) {
            try {
                writeRowsUnchecked(key, source)
            } catch (failure: Throwable) {
                File(dir, "$key.tmp").delete()
                staged.remove(key)
                throw failure
            }
        }

        private fun writeRowsUnchecked(key: String, source: ((JSONArray) -> Unit) -> Unit) {
            JsonWriter(tmp(key).bufferedWriter()).use { writer ->
                writer.beginArray()
                source { page ->
                    for (i in 0 until page.length()) {
                        val row = page.getJSONObject(i)
                        writer.beginObject()
                        row.keys().forEach { name ->
                            when (val value = row.get(name)) {
                                is String -> writer.name(name).value(value)
                                is Number -> writer.name(name).value(value)
                                is Boolean -> writer.name(name).value(value)
                                else -> Unit
                            }
                        }
                        writer.endObject()
                    }
                }
                writer.endArray()
            }
        }

        fun writeObject(key: String, value: JSONObject) {
            tmp(key).writeText(value.toString())
        }

        fun commit(modules: List<String>, now: Long) {
            writeObject("modules", JSONObject().put("names", JSONArray(modules)))
            writeObject("meta", JSONObject().put("lastSynced", now))
            staged.forEach { key ->
                val tmp = File(dir, "$key.tmp")
                if (!tmp.renameTo(file(key))) {
                    tmp.copyTo(file(key), overwrite = true)
                    tmp.delete()
                }
            }
        }

        fun abort() {
            dir.listFiles { f -> f.extension == "tmp" }?.forEach { it.delete() }
        }
    }

    /** Replaces the row with the same id, or appends it, keeping only top-level scalar fields. */
    @Synchronized
    fun upsertRow(key: String, row: JSONObject) = upsertRows(key, listOf(row))

    @Synchronized
    fun upsertRows(key: String, changed: List<JSONObject>) {
        if (changed.isEmpty()) return
        val rows = (readRows(key) ?: emptyList()).toMutableList()
        for (row in changed) {
            val index = rows.indexOfFirst { it.optString("id") == row.optString("id") }
            if (index >= 0) rows[index] = row else rows.add(row)
        }
        writeAll(key, rows)
    }

    fun deleteRow(key: String, id: String) {
        writeAll(key, (readRows(key) ?: return).filter { it.optString("id") != id })
    }

    /** Replaces the cached payments of one invoice with [fresh], leaving other invoices' payments alone. */
    fun replaceInvoicePayments(invoiceId: String, fresh: List<JSONObject>) {
        val others = (readRows("paiements") ?: emptyList()).filter { it.optString("facid") != invoiceId }
        writeAll("paiements", others + fresh)
    }

    fun replaceRows(key: String, rows: List<JSONObject>) = writeAll(key, rows)

    private fun writeAll(key: String, rows: List<JSONObject>) {
        val tmp = File(dir, "$key.upsert")
        JsonWriter(tmp.bufferedWriter()).use { writer ->
            writer.beginArray()
            rows.forEach { r ->
                writer.beginObject()
                r.keys().forEach { name ->
                    when (val value = r.get(name)) {
                        is String -> writer.name(name).value(value)
                        is Number -> writer.name(name).value(value)
                        is Boolean -> writer.name(name).value(value)
                        else -> Unit
                    }
                }
                writer.endObject()
            }
            writer.endArray()
        }
        if (!tmp.renameTo(file(key))) { tmp.copyTo(file(key), overwrite = true); tmp.delete() }
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }
}

object SyncService {
    /**
     * Fetches all invoices of one client (`thirdparty_ids`), caches them, and returns the one with [invoiceId].
     * The returned row still has its nested lines, which the cache drops.
     */
    fun refreshClientInvoices(api: DolibarrApi, cache: OfflineCache, socid: String, invoiceId: String): JSONObject? {
        val rows = mutableListOf<JSONObject>()
        api.forEachPage("invoices", "&sortfield=t.rowid&sortorder=ASC&thirdparty_ids=$socid") { page ->
            for (i in 0 until page.length()) page.optJSONObject(i)?.let { rows.add(it) }
        }
        cache.upsertRows("invoices", rows)
        return rows.firstOrNull { it.optString("id") == invoiceId }
    }

    /** Re-fetches every row of one list endpoint and replaces its cache, leaving everything else alone. */
    fun refreshEndpoint(api: DolibarrApi, cache: OfflineCache, endpoint: String) {
        val rows = mutableListOf<JSONObject>()
        api.forEachPage(endpoint) { page -> for (i in 0 until page.length()) page.optJSONObject(i)?.let { rows.add(it) } }
        cache.replaceRows(endpoint, rows)
    }

    /**
     * Fetches all quotations of one client and caches them. Returns the one with [quotationId] (with its lines),
     * falling back to `proposals/{id}` when the list does not contain it.
     */
    fun refreshClientQuotations(api: DolibarrApi, cache: OfflineCache, socid: String, quotationId: String): JSONObject? {
        val rows = mutableListOf<JSONObject>()
        try {
            api.forEachPage("proposals", "&sortfield=t.rowid&sortorder=ASC&thirdparty_ids=$socid") { page ->
                for (i in 0 until page.length()) page.optJSONObject(i)?.let { rows.add(it) }
            }
            cache.upsertRows("proposals", rows)
        } catch (e: ApiException) {
            if (quotationId.isEmpty()) throw e
        }
        rows.firstOrNull { it.optString("id") == quotationId }?.let { return it }
        if (quotationId.isEmpty()) return null
        return (api.get("proposals/$quotationId") as? JSONObject)?.also { cache.upsertRow("proposals", it) }
    }

    /** Re-fetches one client and all of that client's invoices. */
    fun refreshClient(api: DolibarrApi, cache: OfflineCache, socid: String) {
        (api.get("thirdparties/$socid") as? JSONObject)?.let { cache.upsertRow("thirdparties", it) }
        refreshClientInvoices(api, cache, socid, "")
        if (cache.readModules()?.any { it in moduleNames } == true) runCatching { refreshClientQuotations(api, cache, socid, "") }
    }

    /** Re-fetches payments dated in [month] or later (newest first, stopping once older than the month). */
    fun refreshPaymentsFrom(api: DolibarrApi, cache: OfflineCache, month: PaymentMonth) {
        val start = paymentMonthStart(month)
        val fetched = mutableListOf<JSONObject>()
        var reachedOlder = false
        try {
            var page = 0
            while (!reachedOlder) {
                val data = api.get("paiements", "?limit=100&page=$page&sortfield=t.datep&sortorder=DESC") as? JSONArray
                    ?: throw ApiException("Dolibarr returned an unexpected list.")
                for (i in 0 until data.length()) {
                    val row = data.optJSONObject(i) ?: continue
                    val millis = paymentMillis(row)
                    if (millis != null && millis < start) reachedOlder = true else fetched.add(row)
                }
                if (data.length() < 100) break
                page++
            }
        } catch (e: ApiException) {
            refreshEndpoint(api, cache, "paiements")
            return
        }
        val kept = (cache.readRows("paiements") ?: emptyList()).filter { row -> paymentMillis(row)?.let { it < start } == true }
        cache.replaceRows("paiements", kept + fetched)
    }

    /** Re-fetches one invoice's payments and refreshes that invoice's cached record. */
    fun syncInvoicePayments(api: DolibarrApi, cache: OfflineCache, invoiceId: String) {
        fun rows(data: Any) = if (data is JSONArray) List(data.length()) { data.optJSONObject(it) }.filterNotNull() else emptyList()
        val sqlFilter = java.net.URLEncoder.encode("(t.fk_facture:=:$invoiceId)", "UTF-8")
        val attempts = listOf<() -> Any>(
            { api.get("paiements", "?sortfield=t.rowid&sortorder=ASC&limit=100&facid=$invoiceId") },
            { api.get("invoices/$invoiceId/payments") },
            { api.get("paiements", "?sqlfilters=$sqlFilter&limit=100") },
        )
        var failure: ApiException? = null
        var fetched: List<JSONObject>? = null
        for (attempt in attempts) {
            try { fetched = rows(attempt()); break } catch (e: ApiException) { failure = e }
        }
        // The server may ignore the filter, so keep only this invoice's payments.
        val stamped = (fetched ?: throw failure!!)
            .map { row -> if (row.optString("facid").isBlank()) JSONObject(row.toString()).put("facid", invoiceId) else row }
            .filter { it.optString("facid") == invoiceId }
        cache.replaceInvoicePayments(invoiceId, stamped)
    }

    val moduleNames = setOf("propal", "proposal", "proposals", "quotation", "quotations")

    fun maxPaymentRowId(payments: List<JSONObject>): Long =
        payments.maxOfOrNull { payment ->
            payment.optString("id").toLongOrNull()
                ?: payment.optString("rowid").toLongOrNull()
                ?: 0L
        } ?: 0L

    private fun writePayments(session: OfflineCache.Session, cache: OfflineCache, api: DolibarrApi) {
        val cached = cache.readRows("paiements").orEmpty()
        val maxRowId = maxPaymentRowId(cached)
        if (cached.isEmpty() || maxRowId <= 0L) {
            session.writeRows("paiements") { sink -> api.forEachPage("paiements", onPage = sink) }
            return
        }

        try {
            session.writeRows("paiements") { sink ->
                cached.chunked(100).forEach { rows ->
                    sink(JSONArray().also { page -> rows.forEach(page::put) })
                }
                val filter = java.net.URLEncoder.encode("(t.rowid:>:$maxRowId)", "UTF-8")
                api.forEachPage(
                    "paiements",
                    "&sortfield=t.rowid&sortorder=ASC&sqlfilters=$filter",
                    sink,
                )
            }
        } catch (failure: ApiException) {
            Log.w("DolirestHttp", "Incremental payment sync failed; falling back to a full refresh.", failure)
            session.writeRows("paiements") { sink -> api.forEachPage("paiements", onPage = sink) }
        }
    }

    /** [onProgress] gets (step, total, label). */
    fun sync(api: DolibarrApi, cache: OfflineCache, onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }) {
        val session = cache.Session()
        try {
            onProgress(0, 6, "Checking modules")
            val response = api.get("setup/modules")
            if (response !is JSONArray) throw ApiException("Dolibarr returned an unexpected module list.")
            val modules = (0 until response.length()).map { response.getString(it).lowercase() }
            val endpoints = buildList {
                add("thirdparties" to "Clients")
                add("invoices" to "Invoices")
                add("paiements" to "Payments")
                if (modules.any { it in moduleNames }) add("proposals" to "Quotations")
            }
            val hasProducts = modules.any { it == "product" || it == "products" }
            val total = 3 + endpoints.size + (if (hasProducts) 1 else 0)

            onProgress(1, total, "Company and user")
            val company = api.get("setup/company") as? JSONObject
                ?: throw ApiException("Dolibarr returned an unexpected company response.")
            session.writeObject("company", company)
            (runCatching { api.get("users/info") }.getOrNull() as? JSONObject)?.let { session.writeObject("user", it) }

            // Countries and states go before clients, because the client form needs them.
            onProgress(2, total, "Countries and states")
            val countries = mutableListOf<Pair<String, String>>()
            runCatching {
                session.writeRows("countries") { sink ->
                    fetchDictionary(api, "setup/dictionary/countries", "&sortfield=label&sortorder=ASC") { page ->
                        for (i in 0 until page.length()) {
                            val row = page.getJSONObject(i)
                            val id = row.opt("id")?.toString() ?: row.opt("rowid")?.toString() ?: ""
                            if (id.isNotEmpty()) countries.add(id to (row.opt("code")?.toString() ?: ""))
                        }
                        sink(page)
                    }
                }
            }
            runCatching {
                session.writeRows("states") { sink -> fetchStatesByCountry(api, countries, sink) }
            }

            endpoints.forEachIndexed { index, (endpoint, label) ->
                onProgress(index + 3, total, label)
                if (endpoint == "paiements") {
                    writePayments(session, cache, api)
                } else {
                    session.writeRows(endpoint) { sink -> api.forEachPage(endpoint, onPage = sink) }
                }
            }
            // Products and warehouses only feed the invoice form, so a failure must not fail the sync.
            if (hasProducts) {
                onProgress(total - 1, total, "Products")
                runCatching { session.writeRows("products") { sink -> api.forEachPage("products", onPage = sink) } }
                runCatching { session.writeRows("warehouses") { sink -> api.forEachPage("warehouses", onPage = sink) } }
            }
            session.commit(modules, System.currentTimeMillis())
            onProgress(total, total, "Done")
        } catch (failure: Throwable) {
            session.abort()
            throw failure
        }
    }

    /** Pages through a dictionary, trying the filter styles the original app tries and treating 404 as empty. */
    private fun fetchDictionary(api: DolibarrApi, endpoint: String, extraQuery: String, onPage: (JSONArray) -> Unit) {
        val styles = listOf(
            "&active=1",
            "&sqlfilters=" + java.net.URLEncoder.encode("(t.active:=:1)", "UTF-8"),
            "",
        )
        var lastError: Exception? = null
        for (filter in styles) {
            val collected = mutableListOf<JSONArray>()
            try {
                api.forEachPage(endpoint, extraQuery + filter) { collected.add(it) }
                collected.forEach(onPage)
                return
            } catch (e: ApiException) {
                if (e.status == 404) return
                lastError = e
            }
        }
        throw lastError ?: ApiException("Could not read $endpoint.")
    }

    /**
     * The states list has no country on each record, so ask for one country at a time (the API's
     * `country` parameter) and stamp the country onto every returned state.
     */
    private fun fetchStatesByCountry(api: DolibarrApi, countries: List<Pair<String, String>>, sink: (JSONArray) -> Unit) {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(5)
        try {
            countries.chunked(5).forEach { batch ->
                val futures = batch.map { (id, code) ->
                    pool.submit<JSONArray> {
                        val result = JSONArray()
                        runCatching {
                            fetchDictionary(api, "setup/dictionary/states", "&country=$id") { page ->
                                for (i in 0 until page.length()) {
                                    val state = page.getJSONObject(i)
                                    state.put("country_id", id)
                                    if (code.isNotEmpty()) state.put("country_code", code)
                                    result.put(state)
                                }
                            }
                        }
                        result
                    }
                }
                futures.forEach { sink(it.get()) }
            }
        } finally {
            pool.shutdown()
        }
    }
}
