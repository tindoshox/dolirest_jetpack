package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class InvoiceDataTest {
    private val invoices = listOf(
        JSONObject("""{"id":"1","ref":"FA-001","socid":"5","status":"1","remaintopay":"10.5"}"""),
        JSONObject("""{"id":"2","ref":"FA-002","socid":"6","status":"2"}"""),
        JSONObject("""{"id":"3","ref":"FA-003","socid":"5","status":"0"}"""),
    )
    private val clients = listOf(JSONObject("""{"id":"5","name":"Acme","town":"Paris"}"""))

    @Test fun filtersByStatusAndSearch() {
        val named = withCustomerNames(invoices, clients)
        assertEquals(listOf("FA-001"), filterInvoices(named, "", InvoiceFilter.Open).map { it.getString("ref") })
        assertEquals(listOf("FA-001", "FA-003"), filterInvoices(named, "acme", InvoiceFilter.All).map { it.getString("ref") })
        assertEquals(listOf("FA-002"), filterInvoices(named, "", InvoiceFilter.Paid).map { it.getString("ref") })
    }

    @Test fun remainingAndOverdue() {
        assertEquals("10.50", invoiceRemaining(invoices[0]))
        assertEquals("—", invoiceRemaining(invoices[1]))
        val late = JSONObject("""{"status":"1","date_lim_reglement":"1000"}""")
        assertEquals("Overdue", invoiceBadgeLabel(late))
        assertEquals("overdue", invoiceBadgeStatus(late))
    }

    @Test fun payableInvoicesExcludesDraftPaidAndSettledInvoices() {
        val rows = invoices + JSONObject("""{"id":"4","ref":"FA-004","status":"1","total_ttc":"20"}""")
        val payments = listOf(JSONObject("""{"facid":"4","amount":"20"}"""))
        val payable = payableInvoices(rows, payments)
        assertEquals(listOf("1"), payable.map { it.invoice.getString("id") })
        assertEquals(10.5, payable.single().outstanding, 0.001)
    }
}

class InvoiceDetailsDataTest {
    @org.junit.Test
    fun lineAndOutstanding() {
        val line = org.json.JSONObject("""{"desc":"Widget","product_ref":"W1","qty":"2","subprice":"10","total_ttc":"23","tva_tx":"15.000"}""")
        val view = invoiceLineView(line)
        org.junit.Assert.assertEquals("Widget", view.title)
        org.junit.Assert.assertEquals("W1 · Qty: 2 × 10.00 (+15% tax)", view.detail)
        org.junit.Assert.assertEquals("23.00", view.total)
        val inv = org.json.JSONObject("""{"id":"1","total_ttc":"50"}""")
        val pay = listOf(org.json.JSONObject("""{"facid":"1","amount":"20"}"""), org.json.JSONObject("""{"facid":"2","amount":"5"}"""))
        org.junit.Assert.assertEquals(30.0, invoiceOutstanding(inv, pay), 0.001)
        org.junit.Assert.assertEquals(0.0, invoiceOutstanding(org.json.JSONObject("""{"remaintopay":"-3"}"""), pay), 0.001)
    }
}
