package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import za.co.smbi.dolirest.invoices.defaultOption
import za.co.smbi.dolirest.invoices.invoiceDocumentPath
import za.co.smbi.dolirest.invoices.optionChoices
import za.co.smbi.dolirest.invoices.optionId
import za.co.smbi.dolirest.invoices.paymentPayload
import za.co.smbi.dolirest.invoices.pdfBytesFromResponse
import za.co.smbi.dolirest.invoices.pdfFileName
import za.co.smbi.dolirest.invoices.validateAmount
import za.co.smbi.dolirest.invoices.validatePaymentNumber
import za.co.smbi.dolirest.workspace.ApiException

class InvoiceActionsDataTest {
    @Test
    fun documentPath() {
        assertEquals("FA1/FA1.pdf", invoiceDocumentPath(JSONObject("""{"ref":"FA1"}""")))
        assertEquals("FA1/x.pdf",
            invoiceDocumentPath(JSONObject("""{"ref":"FA1","last_main_doc":"facture/FA1/x.pdf"}"""))
        )
        assertThrows(ApiException::class.java) { invoiceDocumentPath(JSONObject("""{"ref":"A","last_main_doc":"../x.pdf"}""")) }
        assertThrows(ApiException::class.java) { invoiceDocumentPath(JSONObject("""{}""")) }
        assertEquals("FA_1", pdfFileName(JSONObject("""{"ref":"FA 1"}""")))
    }

    @Test
    fun pdfParsing() {
        val content = java.util.Base64.getEncoder().encodeToString("%PDF-1.4 x".toByteArray())
        val ok = """{"content":"$content","encoding":"base64","content-type":"application/pdf"}"""
        assertEquals(10, pdfBytesFromResponse(ok).size)
        assertThrows(ApiException::class.java) {
            pdfBytesFromResponse(
                ok.replace(
                    "application/pdf",
                    "text/html"
                )
            )
        }
        val bad = java.util.Base64.getEncoder().encodeToString("nope!".toByteArray())
        assertThrows(ApiException::class.java) { pdfBytesFromResponse("""{"content":"$bad","encoding":"base64","content-type":"application/pdf"}""") }
    }

    @Test
    fun paymentValidationAndPayload() {
        assertNull(validateAmount("10", 10.0))
        assertNotNull(validateAmount("0", 10.0))
        assertNotNull(validateAmount("11", 10.0))
        assertNotNull(validatePaymentNumber("123"))
        assertNull(validatePaymentNumber("1234"))
        val p = paymentPayload("5", "12.5", "2026-01-02", "7", "3", "1234")
        assertEquals("12.50", p.getJSONObject("arrayofamounts").getJSONObject("5").getString("amount"))
        assertEquals("2026-01-02", p.getString("datepaye"))
        assertEquals(7, p.getInt("paymentid"))
        assertEquals("yes", p.getString("closepaidinvoices"))
        assertThrows(ApiException::class.java) {
            paymentPayload(
                "5",
                "0",
                "2026-01-02",
                "7",
                "3",
                "1234"
            )
        }
    }
}

class PaymentOptionsTest {
    private val rows = listOf(
        JSONObject("""{"id":"1","code":"CB","label":"Credit card"}"""),
        JSONObject("""{"id":"2","code":"LIQ","label":"Cash"}"""),
        JSONObject("""{"id":"3","code":"CHQ","label":"Cheque"}"""),
    )

    @Test
    fun defaultsToCash() {
        assertEquals("2", optionId(defaultOption(rows, null)!!))
        assertEquals("3", optionId(defaultOption(rows, "3")!!))
        assertEquals("1", optionId(defaultOption(rows.take(1), null)!!))
    }

    @Test
    fun choicesStayFullWhenFieldShowsSelection() {
        assertEquals(listOf("Credit card", "Cash", "Cheque"), optionChoices(rows, "Cash"))
        assertEquals(listOf("Credit card", "Cash", "Cheque"), optionChoices(rows, ""))
        assertEquals(listOf("Cheque"), optionChoices(rows, "che"))
    }
}
