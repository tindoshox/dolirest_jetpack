package za.co.smbi.dolirest.workspace

import android.content.Context
import android.util.Log
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import za.co.smbi.dolirest.dashboard.invoiceStatus
import za.co.smbi.dolirest.payments.PaymentMonth
import za.co.smbi.dolirest.payments.capturePaymentAndUpdateDueDate
import za.co.smbi.dolirest.payments.invoicePaymentRows
import za.co.smbi.dolirest.payments.lastPaymentMonths
import za.co.smbi.dolirest.payments.mergePaymentRange
import za.co.smbi.dolirest.payments.paymentMillis
import za.co.smbi.dolirest.payments.paymentMonthStart
import za.co.smbi.dolirest.payments.paymentRangeQuery
import za.co.smbi.dolirest.payments.shiftPaymentMonth
import za.co.smbi.dolirest.payments.possiblePaymentDuplicates
import za.co.smbi.dolirest.payments.withPaymentRelations
import java.io.File
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** File-backed snapshots kept in app-private storage. */
class OfflineCache(context: Context) {
    private val dir = File(context.filesDir, "offline").apply { mkdirs() }
    private var invalidated = false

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

    private fun invoiceLinesKey(invoiceId: String): String {
        require(invoiceId.toLongOrNull()?.let { it > 0 } == true) { "Invalid invoice id." }
        return "invoice_lines_$invoiceId"
    }

    private fun invoiceReturnProgressKey(invoiceId: String): String {
        require(invoiceId.toLongOrNull()?.let { it > 0 } == true) { "Invalid invoice id." }
        return "invoice_return_$invoiceId"
    }

    fun readInvoiceReturnProgress(invoiceId: String): JSONObject? =
        readObject(invoiceReturnProgressKey(invoiceId))

    fun saveInvoiceReturnProgress(invoiceId: String, progress: JSONObject) {
        val session = Session()
        try {
            session.writeObject(invoiceReturnProgressKey(invoiceId), progress)
        } finally {
            session.abort()
        }
    }

    fun deleteInvoiceReturnProgress(invoiceId: String) {
        val progress = file(invoiceReturnProgressKey(invoiceId))
        if (progress.exists()) check(progress.delete()) { "Could not remove invoice return progress." }
    }

    fun readInvoiceLines(invoiceId: String): List<JSONObject>? {
        val lines = readObject(invoiceLinesKey(invoiceId))?.optJSONArray("lines") ?: return null
        if ((0 until lines.length()).any { lines.optJSONObject(it) == null }) {
            Log.w("DolirestCache", "Invalid cached lines for invoice $invoiceId.")
            return null
        }
        return (0 until lines.length()).map { lines.getJSONObject(it) }
    }

    @Synchronized
    fun replaceInvoiceLines(invoiceId: String, lines: JSONArray) {
        for (i in 0 until lines.length()) {
            if (lines.optJSONObject(i) == null) throw ApiException("Dolibarr returned invalid invoice lines.")
        }
        val session = Session()
        try {
            session.writeObject(invoiceLinesKey(invoiceId), JSONObject().put("lines", lines))
        } finally {
            session.abort()
        }
    }

    fun readModules(): List<String>? = readObject("modules")?.optJSONArray("names")?.let { a ->
        (0 until a.length()).map { a.getString(it) }
    }

    fun lastSynced(): Long? = readObject("meta")?.optLong("lastSynced")?.takeIf { it > 0 }

    fun syncWatermark(): Long? = readObject("meta")?.let { meta ->
        meta.optLong("syncWatermark").takeIf { it > 0 } ?: meta.optLong("lastSynced").takeIf { it > 0 }
    }

    @Synchronized
    fun initialSyncStarted(): Long {
        readObject("initial_sync")?.optLong("started")?.takeIf { it > 0 }?.let { return it }
        val started = System.currentTimeMillis()
        val session = Session()
        try {
            session.writeObject("initial_sync", JSONObject().put("started", started))
        } finally {
            session.abort()
        }
        return started
    }

    fun initialSyncComplete(key: String): Boolean =
        readObject("initial_sync_$key")?.optBoolean("complete") == true

    fun markInitialSyncComplete(key: String) {
        val session = Session()
        try {
            session.writeObject("initial_sync_$key", JSONObject().put("complete", true))
        } finally {
            session.abort()
        }
    }

    @Synchronized
    fun clearInitialSyncProgress() {
        dir.listFiles()?.filter { it.name == "initial_sync.json" || it.name.startsWith("initial_sync_") }
            ?.forEach { check(it.delete()) { "Could not remove initial sync progress." } }
    }

    /** Publishes each complete dataset independently; incomplete datasets keep their previous snapshot. */
    inner class Session {
        private val sessionId = UUID.randomUUID().toString()
        private val staged = mutableSetOf<File>()
        private val stagedInvoiceLines = mutableMapOf<String, File>()

        private fun tmp(key: String) = File(dir, "$key.$sessionId.tmp").also { staged.add(it) }

        private fun publish(key: String, tmp: File) {
            synchronized(this@OfflineCache) {
                check(!invalidated) { "The cache has been cleared." }
                check(tmp.renameTo(file(key))) { "Could not save $key to the offline cache." }
            }
            staged.remove(tmp)
        }

        fun writeRows(key: String, source: ((JSONArray) -> Unit) -> Unit) {
            val temp = tmp(key)
            try {
                writeRowsUnchecked(key, temp, source)
            } catch (failure: Throwable) {
                temp.delete()
                staged.remove(temp)
                throw failure
            }
        }

        private fun writeRowsUnchecked(key: String, temp: File, source: ((JSONArray) -> Unit) -> Unit) {
            JsonWriter(temp.bufferedWriter()).use { writer ->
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
            publish(key, temp)
        }

        fun writeObject(key: String, value: JSONObject) {
            val temp = tmp(key)
            temp.writeText(value.toString())
            publish(key, temp)
        }

        fun stageInvoiceLines(row: JSONObject): String? {
            if (!row.has("lines") || row.isNull("lines")) return null
            val lines = row.optJSONArray("lines") ?: throw ApiException("Dolibarr returned invalid invoice lines.")
            val id = row.optString("id")
            val key = invoiceLinesKey(id)
            for (i in 0 until lines.length()) {
                if (lines.optJSONObject(i) == null) throw ApiException("Dolibarr returned invalid invoice lines.")
            }
            val temp = tmp(key)
            temp.writeText(JSONObject().put("lines", lines).toString())
            stagedInvoiceLines.put(id, temp)?.let { previous -> previous.delete(); staged.remove(previous) }
            return id
        }

        fun publishInvoiceLines(initial: Boolean = false) {
            stagedInvoiceLines.forEach { (id, temp) ->
                publish(invoiceLinesKey(id), temp)
                if (initial) markInitialSyncComplete("lines_$id")
            }
            stagedInvoiceLines.clear()
        }

        fun commit(modules: List<String>, now: Long, watermark: Long = now) {
            writeObject("modules", JSONObject().put("names", JSONArray(modules)))
            writeObject("meta", JSONObject().put("lastSynced", now).put("syncWatermark", watermark))
        }

        fun abort() {
            staged.forEach { it.delete() }
            staged.clear()
        }
    }

    /** Replaces the row with the same id, or appends it, keeping only top-level scalar fields. */
    @Synchronized
    fun upsertRow(key: String, row: JSONObject) = upsertRows(key, listOf(row))

    @Synchronized
    fun upsertRows(key: String, changed: List<JSONObject>) {
        if (changed.isEmpty()) return
        val rows = (readRows(key) ?: emptyList()).toMutableList()
        val indexes = rows.mapIndexed { index, row -> row.optString("id") to index }.toMap().toMutableMap()
        for (row in changed) {
            val id = row.optString("id")
            require(id.isNotBlank()) { "Cannot cache $key without an id." }
            val index = indexes[id]
            if (index != null) rows[index] = row else {
                indexes[id] = rows.size
                rows.add(row)
            }
        }
        writeAll(key, rows)
    }

    fun readPendingPayments(): List<JSONObject> = readRows("pending_payments").orEmpty()

    @Synchronized
    fun addPendingPayment(row: JSONObject): String {
        val id = row.optString("id").ifBlank { UUID.randomUUID().toString() }
        upsertRow("pending_payments", JSONObject(row.toString()).put("id", id))
        return id
    }

    @Synchronized
    fun deleteRow(key: String, id: String) {
        writeAll(key, (readRows(key) ?: return).filter { it.optString("id") != id })
    }

    @Synchronized
    fun deleteInvoice(id: String) {
        val linesFile = file(invoiceLinesKey(id))
        val paymentsFile = file(invoicePaymentsKey(id))
        deleteInvoiceReturnProgress(id)
        deleteRow("invoices", id)
        check(!linesFile.exists() || linesFile.delete()) { "Could not remove cached invoice lines." }
        check(!paymentsFile.exists() || paymentsFile.delete()) { "Could not remove cached invoice payments." }
    }

    private fun invoicePaymentsKey(invoiceId: String): String {
        require(invoiceId.toLongOrNull()?.let { it > 0 } == true) { "Invalid invoice id." }
        return "invoice_payments_$invoiceId"
    }

    fun readInvoicePayments(invoiceId: String): List<JSONObject>? = readRows(invoicePaymentsKey(invoiceId))

    /** Keeps invoice allocations separate from whole-payment records used by monthly totals. */
    @Synchronized
    fun replaceInvoicePayments(invoiceId: String, data: Any) {
        val cached = readInvoicePayments(invoiceId) ?: readRows("paiements").orEmpty()
        val fresh = invoicePaymentRows(data, invoiceId, cached)
        writeAll(invoicePaymentsKey(invoiceId), fresh)
    }

    private fun paymentMonthKey(month: PaymentMonth) = "payments_${month.year}_${month.month}"

    fun hasPaymentMonth(month: PaymentMonth): Boolean = readObject(paymentMonthKey(month))?.optBoolean("complete") == true

    @Synchronized
    fun replacePaymentRange(first: PaymentMonth, endExclusive: PaymentMonth, rows: List<JSONObject>) {
        writeAll("paiements",
            mergePaymentRange(readRows("paiements").orEmpty(), rows, first, endExclusive)
        )
        val session = Session()
        try {
            var month = first
            while (month != endExclusive) {
                session.writeObject(paymentMonthKey(month), JSONObject().put("complete", true))
                month = shiftPaymentMonth(month, 1)
            }
        } finally {
            session.abort()
        }
    }

    @Synchronized
    fun replaceRows(key: String, rows: List<JSONObject>) = writeAll(key, rows)

    private fun writeAll(key: String, rows: List<JSONObject>) {
        check(!invalidated) { "The cache has been cleared." }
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

    @Synchronized
    fun clear() {
        invalidated = true
        dir.listFiles()?.forEach { it.delete() }
    }
}

object SyncService {
    /** Re-fetches and caches one invoice, including its lines in the returned object. */
    fun refreshInvoice(api: DolibarrApi, cache: OfflineCache, invoiceId: String, supplier: Boolean = false): JSONObject {
        val row = fetchInvoiceWithLines(api, cache, invoiceId, supplier)
        cache.upsertRow(if (supplier) "supplierinvoices" else "invoices", row)
        return row
    }

    /** Fetches missing invoice lines without replacing the cached invoice summary. */
    fun refreshInvoiceLines(api: DolibarrApi, cache: OfflineCache, invoiceId: String, supplier: Boolean = false): List<JSONObject> {
        val lines = fetchInvoiceWithLines(api, cache, invoiceId, supplier).getJSONArray("lines")
        return List(lines.length()) { lines.getJSONObject(it) }
    }

    private fun fetchInvoiceWithLines(api: DolibarrApi, cache: OfflineCache, invoiceId: String, supplier: Boolean): JSONObject {
        require(invoiceId.toLongOrNull()?.let { it > 0 } == true) { "Invalid invoice id." }
        val endpoint = if (supplier) "supplierinvoices" else "invoices"
        val row = api.get("$endpoint/$invoiceId") as? JSONObject
            ?: throw ApiException("Dolibarr returned an unexpected invoice.")
        if (row.optString("id") != invoiceId) throw ApiException("Dolibarr returned a different invoice.")
        val lines = row.optJSONArray("lines") ?: throw ApiException("Dolibarr did not return invoice lines.")
        if (supplier) row.put("invoice_source", "supplier")
        cache.replaceInvoiceLines(invoiceId, lines)
        return row
    }

    private fun syncOpenInvoiceLines(
        api: DolibarrApi,
        cache: OfflineCache,
        changedIds: Set<String>?,
        checkActive: () -> Unit,
        onProgress: (Int, Int) -> Unit,
        initial: Boolean = false,
        cachedFromList: Set<String> = emptySet(),
    ) {
        val open = cache.readRows("invoices")?.filter { invoiceStatus(it) == "1" }
            ?: throw ApiException("Saved invoices are unavailable.")
        val pending = open.filter { row ->
            val id = row.optString("id")
            require(id.toLongOrNull()?.let { it > 0 } == true) { "Invalid invoice id." }
            !(id in cachedFromList && cache.readInvoiceLines(id) != null) && if (initial) !cache.initialSyncComplete("lines_$id") || cache.readInvoiceLines(id) == null
            else changedIds == null || id in changedIds || cache.readInvoiceLines(id) == null
        }
        onProgress(0, pending.size)
        pending.forEachIndexed { index, row ->
            checkActive()
            fetchInvoiceWithLines(api, cache, row.optString("id"), false)
            if (initial) cache.markInitialSyncComplete("lines_${row.optString("id")}")
            checkActive()
            onProgress(index + 1, pending.size)
        }
    }

    /**
     * Fetches all invoices for one client (`thirdparty_ids`), caches them, and returns the one with [invoiceId].
     * The returned row still has its nested lines, which the cache drops.
     */
    fun refreshClientInvoices(api: DolibarrApi, cache: OfflineCache, socid: String, invoiceId: String, supplier: Boolean = false): JSONObject? {
        val rows = mutableListOf<JSONObject>()
        val session = cache.Session()
        try {
            val endpoint = if (supplier) "supplierinvoices" else "invoices"
            api.forEachPage(endpoint, "&sortfield=t.rowid&sortorder=ASC&thirdparty_ids=$socid") { page ->
                for (i in 0 until page.length()) {
                    val row = page.getJSONObject(i)
                    if (supplier) row.put("invoice_source", "supplier")
                    rows.add(row)
                    session.stageInvoiceLines(row)
                }
            }
            session.publishInvoiceLines()
            cache.upsertRows(if (supplier) "supplierinvoices" else "invoices", rows)
        } finally {
            session.abort()
        }
        return rows.firstOrNull { it.optString("id") == invoiceId }
    }

    /** Re-fetches every row of one list endpoint and replaces its cache, leaving everything else alone. */
    fun refreshEndpoint(api: DolibarrApi, cache: OfflineCache, endpoint: String) {
        val rows = mutableListOf<JSONObject>()
        val session = cache.Session()
        try {
            api.forEachPage(endpoint,
                syncQuery(endpoint), emptyOnNotFound = endpoint == "thirdparties") { page ->
                for (i in 0 until page.length()) {
                    val row = page.getJSONObject(i)
                    if (endpoint == "supplierinvoices") row.put("invoice_source", "supplier")
                    rows.add(row)
                    if (endpoint == "invoices" || endpoint == "supplierinvoices") session.stageInvoiceLines(row)
                }
            }
            if (endpoint == "invoices" || endpoint == "supplierinvoices") session.publishInvoiceLines()
            cache.replaceRows(endpoint, rows)
        } finally {
            session.abort()
        }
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
        (api.get("thirdparties/$socid") as? JSONObject)?.let {
            if (activeThirdParty(it)) cache.upsertRow("thirdparties", it)
            else cache.deleteRow("thirdparties", socid)
        }

        refreshClientInvoices(api, cache, socid, "")
        if (cache.readModules()?.any { it in supplierInvoiceModules } == true) {
            refreshClientInvoices(api, cache, socid, "", supplier = true)
        }
        if (cache.readModules()?.any { it in moduleNames } == true) runCatching { refreshClientQuotations(api, cache, socid, "") }
    }

    fun refreshInvoiceLists(api: DolibarrApi, cache: OfflineCache) {
        refreshEndpoint(api, cache, "invoices")
        if (cache.readModules()?.any { it in supplierInvoiceModules } == true) {
            refreshEndpoint(api, cache, "supplierinvoices")
        }
    }

    /** Fetches and atomically publishes a complete calendar-month range. */
    private fun refreshPaymentRange(
        api: DolibarrApi, cache: OfflineCache, first: PaymentMonth, endExclusive: PaymentMonth,
        onPage: (JSONArray) -> Unit = {},
    ) {
        val fetched = mutableListOf<JSONObject>()
        api.forEachPage("paiements", paymentRangeQuery(first, endExclusive)) { page ->
            onPage(page)
            for (i in 0 until page.length()) {
                val row = page.getJSONObject(i)
                val date = paymentMillis(row) ?: throw ApiException("Dolibarr returned a payment without a valid date.")
                if (date >= paymentMonthStart(first) && date < paymentMonthStart(endExclusive)) fetched.add(row)
            }
        }
        cache.replacePaymentRange(first, endExclusive, fetched)
    }

    fun refreshPaymentMonth(api: DolibarrApi, cache: OfflineCache, month: PaymentMonth) =
        refreshPaymentRange(api, cache, month, shiftPaymentMonth(month, 1))

    /** Re-fetches one invoice's payments without replacing other invoices' payments. */
    fun syncInvoicePayments(api: DolibarrApi, cache: OfflineCache, invoiceId: String) {
        val data = api.get("invoices/$invoiceId/payments")
        cache.replaceInvoicePayments(invoiceId, data)
    }

    data class PendingPaymentSyncResult(
        val submitted: Int,
        val duplicates: Int,
        val failed: Int,
        val dueDateWarnings: Int,
    )

    /** Refreshes affected invoices, checks duplicates, and submits saved payments. */
    fun submitPendingPayments(api: DolibarrApi, cache: OfflineCache): PendingPaymentSyncResult {
        var submitted = 0
        var duplicates = 0
        var failed = 0
        var dueDateWarnings = 0
        cache.readPendingPayments().forEach { pending ->
            try {
                val invoiceId = pending.optString("invoice_id")
                syncInvoicePayments(api, cache, invoiceId)
                val payments = (cache.readRows("paiements").orEmpty() +
                    cache.readInvoicePayments(invoiceId).orEmpty())
                    .distinctBy { it.optString("id").ifBlank { it.toString() } }
                val existing = possiblePaymentDuplicates(
                    withPaymentRelations(
                        payments,
                        cache.readRows("thirdparties").orEmpty(),
                        cache.readRows("invoices").orEmpty(),
                    ),
                    pending.optString("socid"),
                    pending.optLong("payment_date"),
                    pending.optString("number"),
                )
                if (existing.isNotEmpty()) {
                    duplicates++
                    return@forEach
                }
                val dueError = capturePaymentAndUpdateDueDate(
                    invoiceId,
                    JSONObject(pending.optString("payload")),
                    pending.optLong("due_date"),
                    api::send,
                )
                cache.deleteRow("pending_payments", pending.optString("id"))
                submitted++
                if (dueError != null) dueDateWarnings++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        return PendingPaymentSyncResult(submitted, duplicates, failed, dueDateWarnings)
    }

    val moduleNames = setOf("propal", "proposal", "proposals", "quotation", "quotations")
    private val supplierInvoiceModules = setOf("supplier_invoice", "supplierinvoices", "fournisseur")

    private fun syncRecentPayments(api: DolibarrApi, cache: OfflineCache, onPage: (JSONArray) -> Unit) {
        val current = lastPaymentMonths().first()
        refreshPaymentRange(api, cache,
            shiftPaymentMonth(current, -1),
            shiftPaymentMonth(current, 1), onPage)
    }

    /** [onProgress] gets (step, total, label). */
    fun sync(
        api: DolibarrApi,
        cache: OfflineCache,
        manual: Boolean = true,
        checkActive: () -> Unit = {},
        onProgress: (Int, Int, String) -> Unit = { _, _, _ -> },
    ) {
        val watermark = cache.syncWatermark()
        val initial = watermark == null
        val started = if (initial) cache.initialSyncStarted() else System.currentTimeMillis()
        if (!manual && watermark != null) {
            syncChanges(api, cache, watermark, started, checkActive, onProgress)
            return
        }
        val syncApi = if (initial) api.pacedForInitialSync(checkActive) else api
        val session = cache.Session()
        try {
            onProgress(0, 6, "Checking modules")
            val savedModules = if (initial && cache.initialSyncComplete("modules")) cache.readModules() else null
            val modules = savedModules ?: run {
                val response = syncApi.get("setup/modules")
                if (response !is JSONArray) throw ApiException("Dolibarr returned an unexpected module list.")
                val fetched = (0 until response.length()).map { response.getString(it).lowercase() }
                checkActive()
                session.writeObject("modules", JSONObject().put("names", JSONArray(fetched)))
                if (initial) cache.markInitialSyncComplete("modules")
                fetched
            }
            val endpoints = buildList {
                add("thirdparties" to "Clients")
                add("invoices" to "Invoices")
                if (modules.any { it in supplierInvoiceModules }) add("supplierinvoices" to "Supplier invoices")
                add("paiements" to "Payments")
                if (modules.any { it in moduleNames }) add("proposals" to "Quotations")
            }
            val hasProducts = modules.any { it == "product" || it == "products" }
            val total = 4 + endpoints.size + (if (hasProducts) 1 else 0)
            val linesFromList = mutableSetOf<String>()

            onProgress(1, total, "Company and user")
            if (!initial || !cache.initialSyncComplete("company") || cache.readObject("company") == null) {
                val company = syncApi.get("setup/company") as? JSONObject
                    ?: throw ApiException("Dolibarr returned an unexpected company response.")
                session.writeObject("company", company)
                if (initial) cache.markInitialSyncComplete("company")
            }
            if (!initial || !cache.initialSyncComplete("user") || cache.readObject("user") == null) {
                try {
                    val user = syncApi.get("users/info") as? JSONObject
                        ?: throw ApiException("Dolibarr returned an unexpected user response.")
                    session.writeObject("user", user)
                    if (initial) cache.markInitialSyncComplete("user")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("DolirestHttp", "Could not load user information.", e)
                }
            }

            // Countries and states go before clients, because the client form needs them.
            onProgress(2, total, "Countries and states")
            if (!initial || !cache.initialSyncComplete("countries") || cache.readRows("countries") == null) {
                session.writeRows("countries") { sink ->
                    syncApi.forEachPage("setup/dictionary/countries",
                        syncQuery("setup/dictionary/countries")
                    ) { page ->
                        checkActive()
                        sink(page)
                    }
                }
                if (initial) cache.markInitialSyncComplete("countries")
            }
            val countries = cache.readRows("countries")?.mapNotNull { row ->
                val id = row.optString("id").ifBlank { row.optString("rowid") }
                id.takeIf { it.isNotEmpty() }?.let { it to row.optString("code") }
            } ?: throw ApiException("Saved countries are unavailable.")
            if (!initial || !cache.initialSyncComplete("states") || cache.readRows("states") == null) {
                session.writeRows("states") { sink -> fetchStatesByCountry(syncApi, countries, checkActive, sink) }
                if (initial) cache.markInitialSyncComplete("states")
            }

            endpoints.forEachIndexed { index, (endpoint, label) ->
                onProgress(index + 3, total, label)
                val paymentMonth = lastPaymentMonths().first()
                val checkpoint = when (endpoint) {
                    "paiements" -> "payments_${paymentMonth.year}_${paymentMonth.month}"
                    "invoices" -> "invoices_with_lines"
                    "supplierinvoices" -> "supplier_invoices"
                    else -> endpoint
                }
                val available = if (endpoint == "paiements") {
                    cache.hasPaymentMonth(paymentMonth) && cache.hasPaymentMonth(
                        shiftPaymentMonth(
                            paymentMonth,
                            -1
                        )
                    ) &&
                        cache.readRows("paiements") != null
                } else cache.readRows(endpoint) != null
                if (initial && cache.initialSyncComplete(checkpoint) && available) return@forEachIndexed
                var fetched = 0
                val pageProgress: (JSONArray) -> Unit = { page ->
                    checkActive()
                    fetched += page.length()
                    onProgress(index + 3, total, "$label: $fetched downloaded")
                }
                if (endpoint == "paiements") {
                    syncRecentPayments(syncApi, cache, pageProgress)
                } else {
                    session.writeRows(endpoint) { sink ->
                        syncApi.forEachPage(endpoint,
                            syncQuery(endpoint), emptyOnNotFound = endpoint == "thirdparties") { page ->
                            pageProgress(page)
                            if (endpoint == "invoices" || endpoint == "supplierinvoices") {
                                for (i in 0 until page.length()) {
                                    val row = page.getJSONObject(i)
                                    session.stageInvoiceLines(row)?.let(linesFromList::add)
                                }
                            }
                            sink(page)
                        }
                        if (endpoint == "invoices" || endpoint == "supplierinvoices") session.publishInvoiceLines(initial)
                    }
                }
                if (initial) cache.markInitialSyncComplete(checkpoint)
            }
            // Warehouses only feed the invoice form, so a failure must not fail the sync.
            if (hasProducts) {
                onProgress(total - 2, total, "Products")
                if (!initial || !cache.initialSyncComplete("products") || cache.readRows("products") == null) {
                    var fetched = 0
                    session.writeRows("products") { sink ->
                        syncApi.forEachPage("products", syncQuery("products")) { page ->
                            checkActive()
                            fetched += page.length()
                            onProgress(total - 2, total, "Products: $fetched downloaded")
                            sink(page)
                        }
                    }
                    if (initial) cache.markInitialSyncComplete("products")
                }
                if (!initial || !cache.initialSyncComplete("warehouses") || cache.readRows("warehouses") == null) {
                    try {
                        session.writeRows("warehouses") { sink -> syncApi.forEachPage("warehouses", onPage = sink) }
                        if (initial) cache.markInitialSyncComplete("warehouses")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("DolirestHttp", "Could not load warehouses.", e)
                    }
                }
            }
            syncOpenInvoiceLines(syncApi, cache, null, checkActive, { completed, count ->
                onProgress(total - 1, total, "Open invoice lines: $completed of $count downloaded")
            }, initial = initial, cachedFromList = linesFromList)
            checkActive()
            session.commit(modules, System.currentTimeMillis(), started)
            if (initial) {
                try {
                    cache.clearInitialSyncProgress()
                } catch (e: Exception) {
                    Log.w("DolirestCache", "Could not remove completed initial sync progress.", e)
                }
            }
            onProgress(total, total, "Done")
        } catch (failure: Throwable) {
            session.abort()
            throw failure
        }
    }

    private fun syncChanges(
        api: DolibarrApi,
        cache: OfflineCache,
        watermark: Long,
        started: Long,
        checkActive: () -> Unit,
        onProgress: (Int, Int, String) -> Unit,
    ) {
        val modules = cache.readModules() ?: throw ApiException("Saved module information is unavailable. Run a manual sync.")
        val session = cache.Session()
        try {
            var changedInvoiceIds = emptySet<String>()
            val linesFromList = mutableSetOf<String>()
            listOf("thirdparties" to "Clients", "invoices" to "Invoices").forEachIndexed { index, (endpoint, label) ->
                onProgress(index, 4, label)
                val changed = mutableListOf<JSONObject>()
                val query = if (cache.readRows(endpoint) == null) syncQuery(endpoint) else modifiedSinceQuery(
                    endpoint,
                    watermark
                )
                api.forEachPage(endpoint, query, emptyOnNotFound = endpoint == "thirdparties") { page ->
                    checkActive()
                    for (i in 0 until page.length()) {
                        val row = page.getJSONObject(i)
                        changed.add(row)
                        if (endpoint == "invoices") session.stageInvoiceLines(row)?.let(linesFromList::add)
                    }
                    onProgress(index, 4, "$label: ${changed.size} downloaded")
                }
                checkActive()
                if (endpoint == "invoices") session.publishInvoiceLines()
                if (changed.isNotEmpty()) cache.upsertRows(endpoint, changed)
                else if (cache.readRows(endpoint) == null) cache.replaceRows(endpoint, emptyList())
                if (endpoint == "invoices") changedInvoiceIds = changed.map { it.optString("id") }.toSet()
            }
            onProgress(2, 4, "Payments")
            var count = 0
            syncRecentPayments(api, cache) { page ->
                checkActive()
                count += page.length()
                onProgress(2, 4, "Payments: $count downloaded")
            }
            syncOpenInvoiceLines(api, cache, changedInvoiceIds, checkActive, { completed, count ->
                onProgress(3, 4, "Open invoice lines: $completed of $count downloaded")
            }, cachedFromList = linesFromList)
            checkActive()
            session.commit(modules, System.currentTimeMillis(), started)
            onProgress(4, 4, "Done")
        } catch (failure: Throwable) {
            session.abort()
            throw failure
        }
    }

    /**
     * The states list has no country on each record, so ask for one country at a time (the API's
     * `country` parameter) and stamp the country onto every returned state.
     */
    private fun fetchStatesByCountry(
        api: DolibarrApi, countries: List<Pair<String, String>>, checkActive: () -> Unit, sink: (JSONArray) -> Unit,
    ) {
        val pool = Executors.newFixedThreadPool(5)
        try {
            countries.chunked(5).forEach { batch ->
                val futures = batch.map { (id, code) ->
                    pool.submit<JSONArray> {
                        val result = JSONArray()
                        api.forEachPage("setup/dictionary/states", syncQuery("setup/dictionary/states") + "&country=$id") { page ->
                            checkActive()
                            for (i in 0 until page.length()) {
                                val state = page.getJSONObject(i)
                                state.put("country_id", id)
                                if (code.isNotEmpty()) state.put("country_code", code)
                                result.put(state)
                            }
                        }
                        result
                    }
                }
                futures.forEach {
                    try {
                        sink(it.get())
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }
            }
        } finally {
            pool.shutdown()
        }
    }
}
