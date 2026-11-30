package za.co.smbi.dolirest

import android.content.ContextWrapper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import za.co.smbi.dolirest.invoices.InvoiceDetails
import za.co.smbi.dolirest.workspace.Credentials
import za.co.smbi.dolirest.workspace.DolibarrApi
import za.co.smbi.dolirest.workspace.OfflineCache
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class InvoiceDetailsCacheTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "invoice-lines-test-${UUID.randomUUID()}").apply { mkdirs() }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun cachedLinesRemainVisibleWhenInvoiceRefreshFails() {
        val cache = OfflineCache(object : ContextWrapper(context) {
            override fun getFilesDir(): File = directory
        })
        val invoice = JSONObject("""{"id":"1","status":"1","totalpaid":"0"}""")
        cache.replaceRows("invoices", listOf(invoice))
        cache.replaceInvoiceLines("1", JSONArray("""[{"id":"1","desc":"Cached item","qty":2}]"""))
        val api = DolibarrApi(Credentials("127.0.0.1:1", "test", "1234"))
        compose.setContent {
            MaterialTheme { InvoiceDetails(invoice, cache, api, refresh = 0) }
        }

        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Could not refresh this invoice or its payments. Showing saved data.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Cached item").assertExists()
    }
}
