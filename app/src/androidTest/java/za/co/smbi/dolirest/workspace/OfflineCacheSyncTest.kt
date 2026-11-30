package za.co.smbi.dolirest

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import za.co.smbi.dolirest.payments.PaymentMonth
import za.co.smbi.dolirest.payments.paymentMonthStart
import za.co.smbi.dolirest.workspace.ApiException
import za.co.smbi.dolirest.workspace.Credentials
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.FETCH_PAGE_SIZE
import za.co.smbi.dolirest.workspace.OfflineCache
import za.co.smbi.dolirest.workspace.SyncService
import java.io.File
import java.net.ServerSocket
import java.net.InetAddress
import java.net.URLDecoder
import java.util.UUID
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class OfflineCacheSyncTest {
    private lateinit var directory: File
    private lateinit var cache: OfflineCache

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(context.cacheDir, "sync-test-${UUID.randomUUID()}").apply { mkdirs() }
        cache = OfflineCache(object : ContextWrapper(context) {
            override fun getFilesDir(): File = directory
        })
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun interruptedSyncKeepsCompletedListsAndPreviousIncompleteList() {
        cache.replaceRows("invoices", listOf(JSONObject().put("id", "old")))
        val session = cache.Session()
        session.writeRows("thirdparties") { sink -> sink(JSONArray().put(JSONObject().put("id", "new"))) }
        try {
            session.writeRows("invoices") { sink ->
                sink(JSONArray().put(JSONObject().put("id", "partial")))
                throw IllegalStateException("connection failed")
            }
            fail("Expected failure")
        } catch (_: IllegalStateException) {
            session.abort()
        }
        assertEquals("new", cache.readRows("thirdparties")!!.single().getString("id"))
        assertEquals("old", cache.readRows("invoices")!!.single().getString("id"))
        assertNull(cache.lastSynced())
    }

    @Test
    fun completedSyncRecordsTimestamp() {
        val session = cache.Session()
        session.writeRows("invoices") { sink -> sink(JSONArray().put(JSONObject().put("id", "1"))) }
        session.commit(listOf("product"), 1234L)
        assertEquals(1234L, cache.lastSynced())
        assertEquals(listOf("product"), cache.readModules())
    }

    @Test
    fun initialSyncResumesDatasetsAfterInterruptedDownload() {
        val firstPaths = runInitialAttempt(listOf(
            200 to "[]", 200 to "{}", 200 to "{}", 200 to "[]", 200 to "[]",
            503 to """{"error":"timeout"}""",
        ), shouldFail = true)
        assertTrue(firstPaths.last().contains("/invoices?"))
        assertNull(cache.lastSynced())
        val started = cache.initialSyncStarted()
        val reopened = OfflineCache(object :
            ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getFilesDir(): File = directory
        })
        assertEquals(started, reopened.initialSyncStarted())
        val resumedPaths = runInitialAttempt(listOf(200 to "[]", 200 to "[]"), targetCache = reopened)
        assertEquals(2, resumedPaths.size)
        assertTrue(resumedPaths[0].contains("/invoices?"))
        assertTrue(resumedPaths[1].contains("/paiements?"))
        assertEquals(started, reopened.syncWatermark())
        assertNotNull(reopened.lastSynced())
        assertFalse(reopened.initialSyncComplete("countries"))
    }

    @Test
    fun incompleteDatasetIsRetriedFromFirstPageWithoutPublishingPartialRows() {
        cache.replaceRows("thirdparties", listOf(JSONObject("""{"id":"previous"}""")))
        val fullPage = JSONArray().apply {
            repeat(FETCH_PAGE_SIZE) { put(JSONObject().put("id", (it + 1).toString())) }
        }.toString()
        val paths = runInitialAttempt(listOf(
            200 to "[]", 200 to "{}", 200 to "{}", 200 to "[]", 200 to fullPage,
            503 to """{"error":"timeout"}""",
        ), shouldFail = true)
        assertTrue(paths.last().contains("page=1"))
        assertEquals("previous", cache.readRows("thirdparties")!!.single().getString("id"))
        assertFalse(cache.initialSyncComplete("thirdparties"))
        val resumed = runInitialAttempt(listOf(
            200 to """[{"id":"new"}]""", 200 to "[]", 200 to "[]",
        ))
        assertTrue(resumed.first().contains("/thirdparties?limit=1000&page=0"))
        assertEquals("new", cache.readRows("thirdparties")!!.single().getString("id"))
    }

    @Test
    fun initialSyncResumesOpenInvoiceLinesAfterFailure() {
        val invoices = """[{"id":"1","status":"1"},{"id":"2","status":"1"}]"""
        val paths = runInitialAttempt(listOf(
            200 to "[]", 200 to "{}", 200 to "{}", 200 to "[]", 200 to "[]",
            200 to invoices, 200 to "[]", 200 to """{"id":"1","lines":[]}""",
            503 to """{"error":"timeout"}""",
        ), shouldFail = true)
        assertEquals("/api/index.php/invoices/2", paths.last())
        assertNotNull(cache.readInvoiceLines("1"))
        val started = cache.initialSyncStarted()
        val resumed = runInitialAttempt(listOf(200 to """{"id":"2","lines":[]}"""))
        assertEquals(listOf("/api/index.php/invoices/2"), resumed)
        assertEquals(started, cache.syncWatermark())
    }

    @Test
    fun initialSyncCachesInvoiceListLinesWithoutDetailRequests() {
        val invoices = """[
            {"id":"1","status":"1","lines":[{"id":"11","desc":"Open","extra":{"value":"kept"}}]},
            {"id":"2","status":"1","lines":[]},
            {"id":"3","status":"2","lines":[{"id":"31","desc":"Paid"}]}
        ]"""
        val paths = runInitialAttempt(listOf(
            200 to "[]", 200 to "{}", 200 to "{}", 200 to "[]", 200 to "[]",
            200 to invoices, 200 to "[]",
        ))
        assertEquals(7, paths.size)
        assertTrue(paths.none { it.endsWith("/invoices/1") || it.endsWith("/invoices/2") || it.endsWith("/invoices/3") })
        assertEquals("Open", cache.readInvoiceLines("1")!!.single().getString("desc"))
        assertEquals("kept", cache.readInvoiceLines("1")!!.single().getJSONObject("extra").getString("value"))
        assertTrue(cache.readInvoiceLines("2")!!.isEmpty())
        assertEquals("Paid", cache.readInvoiceLines("3")!!.single().getString("desc"))
    }

    @Test
    fun interruptedInvoiceListDoesNotPublishStagedLines() {
        cache.replaceRows("invoices", listOf(JSONObject("""{"id":"1","status":"1"}""")))
        cache.replaceInvoiceLines("1", JSONArray("""[{"desc":"previous"}]"""))
        val fullPage = JSONArray().apply {
            put(JSONObject("""{"id":"1","status":"1","lines":[{"desc":"partial"}]}"""))
            repeat(FETCH_PAGE_SIZE - 1) { put(JSONObject().put("id", (it + 2).toString())) }
        }.toString()
        runInitialAttempt(listOf(
            200 to "[]", 200 to "{}", 200 to "{}", 200 to "[]", 200 to "[]",
            200 to fullPage, 503 to """{"error":"timeout"}""",
        ), shouldFail = true)
        assertEquals("previous", cache.readInvoiceLines("1")!!.single().getString("desc"))
        assertEquals("1", cache.readRows("invoices")!!.single().getString("id"))
        assertFalse(cache.initialSyncComplete("invoices_with_lines"))
    }

    private fun runInitialAttempt(
        responses: List<Pair<Int, String>>, shouldFail: Boolean = false, targetCache: OfflineCache = cache,
    ): List<String> {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val paths = mutableListOf<String>()
            val worker = thread {
                responses.forEach { (status, body) ->
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val reader = socket.getInputStream().bufferedReader()
                        paths.add(reader.readLine().split(" ")[1])
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status ${if (status == 200) "OK" else "Service Unavailable"}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
            val api = DolibarrApi(Credentials("127.0.0.1:${server.localPort}", "test", "1234"))
            try {
                SyncService.sync(api, targetCache, manual = false)
                if (shouldFail) fail("Expected initial sync failure")
            } catch (e: ApiException) {
                if (!shouldFail) throw e
                assertEquals(503, e.status)
            }
            worker.join(10_000)
            assertFalse(worker.isAlive)
            return paths
        }
    }

    @Test
    fun clearedCacheRejectsInFlightWrites() {
        val session = cache.Session()
        try {
            session.writeRows("invoices") { sink ->
                sink(JSONArray().put(JSONObject().put("id", "1")))
                cache.clear()
            }
            fail("Expected invalidated cache to reject publication")
        } catch (_: IllegalStateException) {
            session.abort()
        }
        assertNull(cache.readRows("invoices"))
        assertNull(cache.lastSynced())
    }

    @Test
    fun invoicePaymentRefreshPreservesOtherInvoicesAndRejectsBadResponses() {
        cache.replaceRows("paiements", listOf(
            JSONObject("""{"id":"1","facid":"1","ref":"P1","amount":10}"""),
            JSONObject("""{"id":"2","facid":"2","ref":"P2","amount":20}"""),
        ))
        cache.replaceInvoicePayments("1", JSONArray("""[{"typeline":"payment","ref":"P1","amount":15}]"""))
        assertEquals(listOf("1", "2"), cache.readRows("paiements")!!.map { it.getString("id") })
        assertEquals("1", cache.readInvoicePayments("1")!!.single().getString("id"))
        try {
            cache.replaceInvoicePayments("1", JSONObject())
            fail("Expected invalid response")
        } catch (_: ApiException) {
        }
        assertEquals(2, cache.readRows("paiements")!!.size)
        assertEquals("15", cache.readInvoicePayments("1")!!.single().getString("amount"))
    }

    @Test
    fun monthRefreshLoadsOnlyRequestedMonthAndPreservesOtherMonths() {
        val month = PaymentMonth(2026, 4)
        val old = PaymentMonth(2026, 1)
        val oldDate = paymentMonthStart(old) / 1000
        val monthDate = paymentMonthStart(month) / 1000
        cache.replaceRows("paiements", listOf(JSONObject().put("id", "1").put("date", oldDate)))
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            var path = ""
            val worker = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    path = URLDecoder.decode(reader.readLine().split(" ")[1], "UTF-8")
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val bytes = """[{"id":"2","date":$monthDate,"amount":5}]""".toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes); flush()
                    }
                }
            }
            SyncService.refreshPaymentMonth(
                DolibarrApi(
                    Credentials(
                        "127.0.0.1:${server.localPort}",
                        "test",
                        "1234"
                    )
                ), cache, month)
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertTrue(path.contains("(t.datep:>=:'2026-05-01') and (t.datep:<:'2026-06-01')"))
            assertEquals(listOf("1", "2"), cache.readRows("paiements")!!.map { it.getString("id") })
            assertTrue(cache.hasPaymentMonth(month))
            assertFalse(cache.hasPaymentMonth(old))
        }
    }

    @Test
    fun failedMonthRefreshKeepsPreviousRowsAndIsNotMarkedComplete() {
        val month = PaymentMonth(2026, 4)
        cache.replaceRows("paiements", listOf(JSONObject().put("id", "1").put("date", paymentMonthStart(
            month
        ) / 1000)))
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val worker = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    reader.readLine()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val bytes = """{"error":"unavailable"}""".toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes); flush()
                    }
                }
            }
            try {
                SyncService.refreshPaymentMonth(
                    DolibarrApi(
                        Credentials(
                            "127.0.0.1:${server.localPort}",
                            "test",
                            "1234"
                        )
                    ), cache, month)
                fail("Expected refresh failure")
            } catch (e: ApiException) {
                assertEquals(503, e.status)
            }
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertFalse(cache.hasPaymentMonth(month))
            assertEquals("1", cache.readRows("paiements")!!.single().getString("id"))
        }
    }

    @Test
    fun invoiceLinesPersistIndependentlyAndInvalidUpdatesKeepPreviousLines() {
        cache.replaceInvoiceLines("1", JSONArray("""[{"id":"11","desc":"Saved","nested":{"a":1}}]"""))
        cache.replaceInvoiceLines("2", JSONArray())
        val reopened = OfflineCache(object :
            ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getFilesDir(): File = directory
        })
        assertEquals("Saved", reopened.readInvoiceLines("1")!!.single().getString("desc"))
        assertEquals(1, reopened.readInvoiceLines("1")!!.single().getJSONObject("nested").getInt("a"))
        assertTrue(reopened.readInvoiceLines("2")!!.isEmpty())
        assertNull(reopened.readInvoiceLines("3"))
        try {
            cache.replaceInvoiceLines("1", JSONArray("""[null]"""))
            fail("Expected invalid lines")
        } catch (_: ApiException) {
        }
        assertEquals("Saved", cache.readInvoiceLines("1")!!.single().getString("desc"))
        cache.replaceRows("invoices", listOf(JSONObject("""{"id":"1"}""")))
        cache.deleteInvoice("1")
        assertNull(cache.readInvoiceLines("1"))
        assertTrue(cache.readInvoiceLines("2")!!.isEmpty())
    }

    @Test
    fun invoiceRefreshFetchesOnlyTheInvoiceAndItsPayments() {
        cache.replaceRows("invoices", listOf(JSONObject("""{"id":"1","totalpaid":"10"}""")))
        cache.replaceRows("paiements", listOf(JSONObject("""{"id":"5","facid":"1","ref":"P5","amount":"10"}""")))
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val paths = mutableListOf<String>()
            val worker = thread {
                repeat(2) {
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val reader = socket.getInputStream().bufferedReader()
                        val request = reader.readLine()
                        paths.add(request.split(" ")[1])
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val body = if (paths.size == 1) """{"id":"1","totalpaid":"15","lines":[{"id":"9","desc":"Online"}]}"""
                        else """[{"typeline":"payment","ref":"P5","amount":15}]"""
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }

                    }
                }
            }
            val api = DolibarrApi(Credentials("127.0.0.1:${server.localPort}", "test", "1234"))
            SyncService.refreshInvoice(api, cache, "1")
            SyncService.syncInvoicePayments(api, cache, "1")
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals(listOf("/api/index.php/invoices/1", "/api/index.php/invoices/1/payments"), paths)
            assertEquals("15", cache.readInvoicePayments("1")!!.single().getString("amount"))
            assertEquals("5", cache.readInvoicePayments("1")!!.single().getString("id"))
            assertEquals("Online", cache.readInvoiceLines("1")!!.single().getString("desc"))
        }
    }

    @Test
    fun automaticSyncRefreshesChangedAndMissingOpenInvoiceLinesOnly() {
        cache.replaceRows("thirdparties", emptyList())
        cache.replaceRows("invoices", listOf(
            JSONObject("""{"id":"1","status":"1"}"""), JSONObject("""{"id":"2","status":"1"}"""),
            JSONObject("""{"id":"3","status":"1"}"""), JSONObject("""{"id":"4","status":"2"}"""),
        ))
        cache.replaceRows("paiements", listOf(JSONObject("""{"id":"10"}""")))
        cache.replaceInvoiceLines("1", JSONArray("""[{"desc":"old"}]"""))
        cache.replaceInvoiceLines("3", JSONArray("""[{"desc":"keep"}]"""))
        cache.Session().commit(emptyList(), 1234L)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val paths = mutableListOf<String>()
            val worker = thread {
                repeat(4) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val reader = socket.getInputStream().bufferedReader()
                        paths.add(reader.readLine().split(" ")[1])
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val body = when (index) {
                            0, 2 -> "[]"
                            1 -> """[{"id":"1","status":"1","lines":[{"desc":"updated"}]}]"""
                            else -> """{"id":"2","lines":[{"desc":"new"}]}"""
                        }
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }

                }
            }
            SyncService.sync(
                DolibarrApi(
                    Credentials(
                        "127.0.0.1:${server.localPort}",
                        "test",
                        "1234"
                    )
                ), cache, manual = false)
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals("/api/index.php/invoices/2", paths.last())
            assertTrue(paths.none { it == "/api/index.php/invoices/1" })
            assertEquals("updated", cache.readInvoiceLines("1")!!.single().getString("desc"))
            assertEquals("new", cache.readInvoiceLines("2")!!.single().getString("desc"))
            assertEquals("keep", cache.readInvoiceLines("3")!!.single().getString("desc"))
            assertNull(cache.readInvoiceLines("4"))
        }
    }

    @Test
    fun failedLineRefreshKeepsCachedLinesAndSyncWatermark() {
        cache.replaceRows("thirdparties", emptyList())
        cache.replaceRows("invoices", listOf(JSONObject("""{"id":"1","status":"1"}""")))
        cache.replaceRows("paiements", listOf(JSONObject("""{"id":"10"}""")))
        cache.replaceInvoiceLines("1", JSONArray("""[{"desc":"previous"}]"""))
        cache.Session().commit(emptyList(), 1234L, 1000L)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val worker = thread {
                repeat(4) { index ->
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        reader.readLine()
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val body = when (index) {
                            1 -> """[{"id":"1","status":"1"}]"""
                            3 -> """{"error":"unavailable"}"""
                            else -> "[]"
                        }
                        val status = if (index == 3) "503 Service Unavailable" else "200 OK"
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
            try {
                SyncService.sync(
                    DolibarrApi(
                        Credentials(
                            "127.0.0.1:${server.localPort}",
                            "test",
                            "1234"
                        )
                    ), cache, manual = false)
                fail("Expected sync failure")
            } catch (e: ApiException) {
                assertEquals(503, e.status)
            }
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals("previous", cache.readInvoiceLines("1")!!.single().getString("desc"))
            assertEquals(1000L, cache.syncWatermark())
        }
    }

    @Test
    fun automaticSyncMergesChangedRowsAndFetchesRecentPayments() {
        cache.replaceRows("thirdparties", listOf(
            JSONObject("""{"id":"1","name":"old"}"""), JSONObject("""{"id":"2","name":"unchanged"}"""),
        ))
        cache.replaceRows("invoices", listOf(
            JSONObject("""{"id":"3","ref":"old"}"""), JSONObject("""{"id":"4","ref":"unchanged"}"""),
        ))
        cache.replaceRows("paiements", listOf(JSONObject("""{"id":"10","amount":"5"}""")))
        val watermark = java.time.Instant.parse("2026-11-29T12:34:56Z").toEpochMilli()
        cache.Session().commit(emptyList(), watermark, watermark)
        ServerSocket(0, 3, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val paths = mutableListOf<String>()
            val worker = thread {
                repeat(3) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val reader = socket.getInputStream().bufferedReader()
                        paths.add(URLDecoder.decode(reader.readLine().split(" ")[1], "UTF-8"))
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val body = when (index) {
                            0 -> """[{"id":"1","name":"updated"},{"id":"5","name":"new"}]"""
                            1 -> """[{"id":"3","ref":"updated"}]"""
                            else -> """[{"id":"11","amount":"6","date":${System.currentTimeMillis() / 1000}}]"""
                        }
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
            val api = DolibarrApi(Credentials("127.0.0.1:${server.localPort}", "test", "1234"))
            SyncService.sync(api, cache, manual = false)
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals(3, paths.size)
            assertTrue(paths[0].contains("/thirdparties?"))
            assertTrue(paths[0].contains("(t.status:=:1) and (t.tms:>=:'2026-11-28 10:34:56')"))
            assertTrue(paths[1].contains("/invoices?"))
            assertTrue(paths[1].contains("(t.tms:>=:'2026-11-28 10:34:56')"))
            assertTrue(paths[2].contains("/paiements?"))
            assertTrue(paths[2].contains("(t.datep:>=:"))
            assertEquals(listOf("updated", "unchanged", "new"), cache.readRows("thirdparties")!!.map { it.getString("name") })
            assertEquals(listOf("updated", "unchanged"), cache.readRows("invoices")!!.map { it.getString("ref") })
            assertEquals(listOf("10", "11"), cache.readRows("paiements")!!.map { it.getString("id") })
            assertTrue(cache.syncWatermark()!! > watermark)
        }
    }

    @Test
    fun failedAutomaticSyncKeepsPreviousWatermark() {
        cache.replaceRows("thirdparties", listOf(JSONObject("""{"id":"1"}""")))
        cache.replaceRows("invoices", listOf(JSONObject("""{"id":"2"}""")))
        cache.Session().commit(emptyList(), 1234L, 1000L)
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val worker = thread {
                repeat(2) { index ->
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        reader.readLine()
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val body = if (index == 0) """[{"id":"1","name":"updated"}]""" else """{"error":"failure"}"""
                        val bytes = body.toByteArray()
                        val status = if (index == 0) "200 OK" else "503 Service Unavailable"
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }

                }
            }
            val api = DolibarrApi(Credentials("127.0.0.1:${server.localPort}", "test", "1234"))
            try {
                SyncService.sync(api, cache, manual = false)
                fail("Expected sync failure")
            } catch (e: ApiException) {
                assertEquals(503, e.status)
            }
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals(1000L, cache.syncWatermark())
            assertEquals(1234L, cache.lastSynced())
            assertEquals("updated", cache.readRows("thirdparties")!!.single().getString("name"))
        }
    }

    @Test
    fun initialSyncKeepsCachedPaymentsAndFetchesRecentMonths() {
        cache.replaceRows("paiements", listOf(JSONObject("""{"id":"10"}""")))
        val paths = runFullSync(manual = false)
        assertTrue(paths.any { it.contains("/thirdparties?") && !it.contains("t.tms") })
        assertTrue(paths.any { it.contains("/invoices?") && !it.contains("t.tms") })
        assertTrue(paths.any { it.contains("/paiements?") && it.contains("(t.datep:>=:") })
        assertEquals(listOf("10", "11"), cache.readRows("paiements")!!.map { it.getString("id") })
        assertEquals("synced", cache.readInvoiceLines("1")!!.single().getString("desc"))
    }

    @Test
    fun manualSyncKeepsFullSnapshotsAndFetchesRecentPayments() {
        cache.replaceRows("paiements", listOf(JSONObject("""{"id":"10"}""")))
        cache.Session().commit(emptyList(), 1234L)
        val paths = runFullSync(manual = true)
        assertTrue(paths.any { it.contains("/thirdparties?") && !it.contains("t.tms") })
        assertTrue(paths.any { it.contains("/invoices?") && !it.contains("t.tms") })
        assertTrue(paths.any { it.contains("/paiements?") && it.contains("(t.datep:>=:") })
        assertEquals(listOf("10", "11"), cache.readRows("paiements")!!.map { it.getString("id") })
        assertEquals("synced", cache.readInvoiceLines("1")!!.single().getString("desc"))
    }

    private fun runFullSync(manual: Boolean): List<String> {
        ServerSocket(0, 7, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            val paths = mutableListOf<String>()
            val worker = thread {
                repeat(8) { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val reader = socket.getInputStream().bufferedReader()
                        paths.add(URLDecoder.decode(reader.readLine().split(" ")[1], "UTF-8"))
                        while (!reader.readLine().isNullOrEmpty()) { }
                        val body = when (index) {
                            1, 2 -> "{}"
                            5 -> """[{"id":"1","status":"1"},{"id":"2","status":"2"}]"""
                            6 -> """[{"id":"11","date":${System.currentTimeMillis() / 1000}}]"""
                            7 -> """{"id":"1","lines":[{"desc":"synced"}]}"""
                            else -> "[]"
                        }
                        val bytes = body.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
            val api = DolibarrApi(Credentials("127.0.0.1:${server.localPort}", "test", "1234"))
            SyncService.sync(api, cache, manual = manual)
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals("/api/index.php/invoices/1", paths.last())
            assertNull(cache.readInvoiceLines("2"))
            return paths
        }
    }

}
