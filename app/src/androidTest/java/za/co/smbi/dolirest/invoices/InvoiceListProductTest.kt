package za.co.smbi.dolirest

import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import za.co.smbi.dolirest.invoices.InvoiceList
import za.co.smbi.dolirest.invoices.startOfToday
import za.co.smbi.dolirest.workspace.Credentials
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class InvoiceListProductTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "invoice-list-test-${UUID.randomUUID()}").apply { mkdirs() }

    @After fun tearDown() { directory.deleteRecursively() }

    @Test fun openInvoiceDueDateFilterCanBeAppliedAndCleared() {
        val cache = OfflineCache(object : ContextWrapper(context) {
            override fun getFilesDir(): File = directory
        })
        val today = startOfToday()
        val tomorrow = java.util.Calendar.getInstance().apply {
            timeInMillis = today
            add(java.util.Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        cache.replaceRows("invoices", listOf(
            JSONObject().put("id", "1").put("ref", "DUE-TODAY").put("status", "1").put("date_lim_reglement", today / 1000),
            JSONObject().put("id", "2").put("ref", "DUE-TOMORROW").put("status", "1").put("date_lim_reglement", tomorrow / 1000),
        ))
        val api = DolibarrApi(Credentials("localhost", "test", "1234"))
        compose.setContent {
            MaterialTheme { InvoiceList(cache, api, false, 0, false, {}, {}, {}, {}) }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("DUE-TODAY").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("DUE-TOMORROW").assertExists()
        compose.onNodeWithText("Filter by due date").performClick()
        compose.onNodeWithText("OK").performClick()
        compose.onNodeWithText("DUE-TODAY").assertExists()
        compose.onNodeWithText("DUE-TOMORROW").assertDoesNotExist()
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("DUE-TOMORROW").assertExists()
    }

    @Test fun showsCachedAndFetchedProductsOnlyWhenEnabled() {
        val cache = OfflineCache(object : ContextWrapper(context) {
            override fun getFilesDir(): File = directory
        })
        cache.replaceRows("invoices", listOf(
            JSONObject("""{"id":"1","ref":"FA-1","status":"1"}"""),
            JSONObject("""{"id":"2","ref":"FA-2","status":"1"}"""),
            JSONObject("""{"id":"3","ref":"FA-PAID","status":"2"}"""),
            JSONObject("""{"id":"4","ref":"FA-DRAFT","status":"0"}"""),
        ))
        cache.replaceInvoiceLines("1", JSONArray("""[{"desc":"BEDFRAME LARGE"}]"""))
        cache.replaceInvoiceLines("3", JSONArray("""[{"desc":"PAID PRODUCT"}]"""))
        cache.replaceInvoiceLines("4", JSONArray("""[{"desc":"DRAFT PRODUCT"}]"""))
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10_000
            var path = ""
            val worker = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    path = reader.readLine().split(" ")[1]
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val body = """{"id":"2","lines":[{"desc":"CHAIR"}]}""".toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
            val api = DolibarrApi(Credentials("127.0.0.1:${server.localPort}", "test", "1234"))
            var showProduct by mutableStateOf(false)
            compose.setContent {
                MaterialTheme {
                    InvoiceList(cache, api, showProduct, 0, false, {}, {}, {}, {})
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("FA-1").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("FA-2").assertExists()
            compose.runOnIdle { showProduct = true }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("FA-2 (CHAIR)").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("FA-1 (BEDFRAME)").assertExists()
            worker.join(10_000)
            assertFalse(worker.isAlive)
            assertEquals("/api/index.php/invoices/2", path)
            assertEquals("CHAIR", cache.readInvoiceLines("2")!!.single().getString("desc"))
            compose.onNodeWithText("All").performClick()
            compose.onNodeWithText("FA-PAID").assertExists()
            compose.onNodeWithText("FA-DRAFT").assertExists()
            compose.runOnIdle { showProduct = false }
            compose.onNodeWithText("FA-1").assertExists()
            compose.onNodeWithText("FA-2").assertExists()
        }
    }
}
