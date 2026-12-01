package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import za.co.smbi.dolirest.invoices.defaultOption
import za.co.smbi.dolirest.invoices.CreditReturnException
import za.co.smbi.dolirest.invoices.CreditReturnStage
import za.co.smbi.dolirest.invoices.creditNotePayload
import za.co.smbi.dolirest.invoices.invoiceDocumentPath
import za.co.smbi.dolirest.invoices.optionChoices
import za.co.smbi.dolirest.invoices.optionId
import za.co.smbi.dolirest.invoices.paymentPayload
import za.co.smbi.dolirest.invoices.performInvoiceReturn
import za.co.smbi.dolirest.invoices.pdfBytesFromResponse
import za.co.smbi.dolirest.invoices.pdfFileName
import za.co.smbi.dolirest.invoices.validateAmount
import za.co.smbi.dolirest.invoices.validatePaymentNumber
import za.co.smbi.dolirest.workspace.ApiException

class InvoiceActionsDataTest {
    @Test
    fun returnFlowCreatesValidatesAndAppliesCreditBeforeMarkingPaid() {
        val invoice = JSONObject("""{"id":"42","socid":"7","ref_customer":"C-123"}""")
        val line = JSONObject("""{"fk_product":"9","desc":"Widget","description":"Widget details","fk_product_type":"0"}""")
        val requests = mutableListOf<Pair<String, String>>()
        var creationPayload: JSONObject? = null

        val creditNoteId = performInvoiceReturn(
            invoice,
            line,
            20.25,
            send = { method, path, body ->
                requests += method to path
                if (path == "invoices") creationPayload = body
                if (path == "invoices") """{"id":"51"}""" else """{"success":true}"""
            },
            get = { path ->
                assertEquals("invoices/51/discount", path)
                JSONObject("""{"id":"61"}""")
            },
        )

        assertEquals("51", creditNoteId)
        assertEquals(
            listOf(
                "POST" to "invoices",
                "POST" to "invoices/51/validate",
                "POST" to "invoices/51/markAsCreditAvailable",
                "POST" to "invoices/42/usecreditnote/61",
                "POST" to "invoices/42/settopaid",
            ),
            requests,
        )
        val credit = requireNotNull(creationPayload)
        assertEquals("42", credit.getString("fk_facture_source"))
        assertEquals("7", credit.getString("socid"))
        assertEquals(2, credit.getString("type").toInt())
        val createdLine = credit.getJSONArray("lines").getJSONObject(0)
        assertEquals("1", createdLine.getString("qty"))
        assertEquals("20.25", createdLine.getString("subprice"))
        assertEquals("9", createdLine.getString("fk_product"))
    }

    @Test
    fun returnFlowStopsAfterFailureAndReportsCreatedCreditNote() {
        val requests = mutableListOf<String>()
        val failure = assertThrows(CreditReturnException::class.java) {
            performInvoiceReturn(
                JSONObject("""{"id":"42","socid":"7"}"""),
                JSONObject("""{"desc":"Widget"}"""),
                20.0,
                send = { _, path, _ ->
                    requests += path
                    if (path.endsWith("validate")) throw ApiException("Validation failed.")
                    if (path == "invoices") """{"id":"51"}""" else """{}"""
                },
                get = { error("The discount must not be fetched after validation fails.") },
            )
        }

        assertEquals(CreditReturnStage.Validate, failure.stage)
        assertEquals("51", failure.creditNoteId)
        assertEquals(listOf("invoices", "invoices/51/validate"), requests)
    }

    @Test
    fun returnFlowCanResumeWithoutCreatingAnotherCreditNote() {
        val requests = mutableListOf<String>()
        val creditNoteId = performInvoiceReturn(
            JSONObject("""{"id":"42","socid":"7"}"""),
            JSONObject("""{"desc":"Widget"}"""),
            20.0,
            send = { _, path, _ ->
                requests += path
                """{}"""
            },
            get = { path ->
                assertEquals("invoices/51/discount", path)
                JSONObject("""{"id":"61"}""")
            },
            existingCreditNoteId = "51",
            startAt = CreditReturnStage.MarkAvailable,
        )

        assertEquals("51", creditNoteId)
        assertEquals(
            listOf(
                "invoices/51/markAsCreditAvailable",
                "invoices/42/usecreditnote/61",
                "invoices/42/settopaid",
            ),
            requests,
        )
    }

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
