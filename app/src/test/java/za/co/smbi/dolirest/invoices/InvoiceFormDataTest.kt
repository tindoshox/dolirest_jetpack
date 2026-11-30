package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import androidx.compose.material3.ExperimentalMaterial3Api
import org.json.JSONArray
import za.co.smbi.dolirest.invoices.InvoiceLineDraft
import za.co.smbi.dolirest.invoices.applyProduct
import za.co.smbi.dolirest.invoices.customerLabel
import za.co.smbi.dolirest.invoices.eligibleCustomers
import za.co.smbi.dolirest.invoices.eligibleProducts
import za.co.smbi.dolirest.invoices.estimatedTotal
import za.co.smbi.dolirest.invoices.invoiceDraftPayload
import za.co.smbi.dolirest.invoices.invoiceLinePayload
import za.co.smbi.dolirest.invoices.isFutureDate
import za.co.smbi.dolirest.invoices.lineErrors
import za.co.smbi.dolirest.invoices.needsWarehouse
import za.co.smbi.dolirest.invoices.preferredWarehouse
import za.co.smbi.dolirest.invoices.productLabel
import za.co.smbi.dolirest.invoices.recordIdFromResponse
import za.co.smbi.dolirest.workspace.ApiException
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.TimeZone

class InvoiceFormDataTest {
    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun invoiceAndPaymentPickerRejectFutureDaysAndYears() {
        val today = _root_ide_package_.za.co.smbi.dolirest.invoices.startOfToday()
        val tomorrow = Calendar.getInstance().apply {
            timeInMillis = today
            add(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis
        val yesterday = Calendar.getInstance().apply {
            timeInMillis = today
            add(Calendar.DAY_OF_MONTH, -1)
        }.timeInMillis
        val year = Calendar.getInstance().get(Calendar.YEAR)
        assertTrue(
            _root_ide_package_.za.co.smbi.dolirest.invoices.PastAndPresentDates.isSelectableDate(
                _root_ide_package_.za.co.smbi.dolirest.invoices.localToPicker(today)
            ))
        assertTrue(
            _root_ide_package_.za.co.smbi.dolirest.invoices.PastAndPresentDates.isSelectableDate(
                _root_ide_package_.za.co.smbi.dolirest.invoices.localToPicker(yesterday)
            ))
        assertFalse(
            _root_ide_package_.za.co.smbi.dolirest.invoices.PastAndPresentDates.isSelectableDate(
                _root_ide_package_.za.co.smbi.dolirest.invoices.localToPicker(tomorrow)
            ))
        assertTrue(_root_ide_package_.za.co.smbi.dolirest.invoices.PastAndPresentDates.isSelectableYear(year))
        assertFalse(_root_ide_package_.za.co.smbi.dolirest.invoices.PastAndPresentDates.isSelectableYear(year + 1))
    }

    @Test
    fun futureDatesAreComparedByLocalCalendarDay() {
        val original = TimeZone.getDefault()
        try {
            for (zone in listOf("Pacific/Kiritimati", "America/Los_Angeles")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                val now = ZonedDateTime.of(2028, 2, 29, 0, 30, 0, 0, TimeZone.getDefault().toZoneId())
                assertFalse(
                    isFutureDate(
                        now.withHour(23).toInstant().toEpochMilli(),
                        now.toInstant().toEpochMilli()
                    )
                )
                assertFalse(
                    isFutureDate(
                        now.minusDays(1).toInstant().toEpochMilli(),
                        now.toInstant().toEpochMilli()
                    )
                )
                assertTrue(
                    isFutureDate(
                        now.plusDays(1).toInstant().toEpochMilli(),
                        now.toInstant().toEpochMilli()
                    )
                )
                assertTrue(
                    isFutureDate(
                        now.plusYears(1).toInstant().toEpochMilli(),
                        now.toInstant().toEpochMilli()
                    )
                )
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun payloadMatchesOriginal() {
        val product = JSONObject("""{"id":"4","ref":"P1","label":"Pipe","price":"12.5","tva_tx":"15","type":"0","fk_default_warehouse":"2"}""")
        val line = applyProduct(InvoiceLineDraft(1), product).copy(quantity = "2")
        assertEquals("Pipe", line.description)
        val body = invoiceDraftPayload(
            "7",
            1_000_000,
            2_000_000,
            " REF ",
            listOf(invoiceLinePayload(line))
        )
        assertEquals(7, body.getInt("socid"))
        assertEquals(1000L, body.getLong("date"))
        assertEquals(2000L, body.getLong("date_lim_reglement"))
        assertEquals("REF", body.getString("ref_customer"))
        val l = body.getJSONArray("lines").getJSONObject(0)
        assertEquals(12.5, l.getDouble("subprice"), 0.0)
        assertEquals(4, l.getInt("fk_product"))
        assertEquals(0, l.getInt("product_type"))
        assertTrue(needsWarehouse(body))
        assertEquals(2, preferredWarehouse(listOf(line)))
    }

    @Test
    fun freeTextAndValidation() {
        val free = InvoiceLineDraft(1, description = "Work", price = "10")
        val payload = invoiceLinePayload(free)
        assertFalse(payload.has("fk_product"))
        assertEquals(0, free.type)
        assertEquals(0, payload.getInt("product_type"))
        assertEquals(1, invoiceLinePayload(free.copy(type = 1)).getInt("product_type"))
        assertFalse(needsWarehouse(JSONObject().put("lines", JSONArray().put(payload))))
        assertFalse(lineErrors(free))
        assertTrue(lineErrors(free.copy(quantity = "0")))
        assertTrue(lineErrors(free.copy(description = " ")))
        assertEquals(10.0 * 1 * 1.0, estimatedTotal(listOf(free)), 0.001)
        assertEquals(23.0, estimatedTotal(listOf(free.copy(price = "20", tax = "15"))), 0.001)
        assertThrows(ApiException::class.java) {
            invoiceDraftPayload(
                "7",
                2000,
                1000,
                "",
                listOf(payload)
            )
        }
        assertThrows(ApiException::class.java) {
            invoiceDraftPayload(
                "x",
                1000,
                2000,
                "",
                listOf(payload)
            )
        }
    }

    @Test
    fun idParsing() {
        assertEquals("12", recordIdFromResponse("12"))
        assertEquals("12", recordIdFromResponse("\"12\""))
        assertEquals("9", recordIdFromResponse("{\"id\":9}"))
        assertNull(recordIdFromResponse("oops"))
    }

    @Test
    fun customersAndProducts() {
        val rows = listOf(JSONObject("""{"id":"1","name":"Zed","client":"1"}"""), JSONObject("""{"id":"2","name":"Abe","client":"1"}"""),
            JSONObject("""{"id":"3","name":"Sup","client":"0","fournisseur":"1"}"""))
        assertEquals(listOf("Abe", "Zed"), eligibleCustomers(rows).map(::customerLabel))
        val products = listOf(JSONObject("""{"ref":"A","label":"x","status":"0"}"""), JSONObject("""{"ref":"B","label":"y","status":"1"}"""),
            JSONObject("""{"ref":"C"}"""))
        assertEquals(listOf("B · y", "C"), eligibleProducts(products).map(::productLabel))
    }
}
