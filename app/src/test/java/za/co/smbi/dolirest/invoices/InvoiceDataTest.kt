package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import za.co.smbi.dolirest.dashboard.invoicesNewestFirst
import java.util.Calendar

class InvoiceDataTest {
    private val invoices = listOf(
        JSONObject("""{"id":"1","ref":"FA-001","socid":"5","status":"1","remaintopay":"10.5"}"""),
        JSONObject("""{"id":"2","ref":"FA-002","socid":"6","status":"2"}"""),
        JSONObject("""{"id":"3","ref":"FA-003","socid":"5","status":"0"}"""),
    )
    private val clients = listOf(JSONObject("""{"id":"5","name":"Acme","town":"Paris"}"""))

    @Test fun filtersByStatusAndSearch() {
        val named =
            _root_ide_package_.za.co.smbi.dolirest.invoices.withCustomerNames(invoices, clients)
        assertEquals(listOf("FA-001"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            named,
            "",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Open
        ).map { it.getString("ref") })
        assertEquals(listOf("FA-001", "FA-003"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            named,
            "acme",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.All
        ).map { it.getString("ref") })
        assertEquals(listOf("FA-002"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            named,
            "",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Paid
        ).map { it.getString("ref") })
    }

    @Test fun creditNotesAreExcludedFromDashboardRecents() {
        val invoices = listOf(
            JSONObject("""{"ref":"FA-001","type":"1","date_creation":"2026-12-01"}"""),
            JSONObject("""{"ref":"AV-001","type":"2","date_creation":"2026-12-02"}"""),
        )

        assertEquals(listOf("FA-001"), invoicesNewestFirst(invoices).map { it.getString("ref") })
    }

    @Test fun searchesClientAddressTownAndPhone() {
        val named = _root_ide_package_.za.co.smbi.dolirest.invoices.withCustomerNames(
            listOf(JSONObject("""{"id":"1","ref":"FA-001","socid":"5","status":"1"}""")),
            listOf(JSONObject("""{"id":"5","name":"Acme","address":"12 Main Street","town":"Paris","phone":"555-1234"}""")),
        )
        val open = _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Open
        listOf("main street", "paris", "555-1234").forEach { query ->
            assertEquals(
                listOf("FA-001"),
                _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(named, query, open)
                    .map { it.getString("ref") },
            )
        }
    }

    @Test fun sortsByDueDateInvoiceDateAndClientName() {
        val rows = listOf(
            JSONObject("""{"ref":"A","status":"1","date_lim_reglement":"300","date":"100","thirdparty_name":"Zeta"}"""),
            JSONObject("""{"ref":"B","status":"1","date_lim_reglement":"100","date":"300","thirdparty_name":"Acme"}"""),
            JSONObject("""{"ref":"C","status":"1","date_lim_reglement":"200","date":"200","thirdparty_name":"Middle"}"""),
        )
        val filter = _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.All
        assertEquals(
            listOf("B", "C", "A"),
            _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
                rows, "", filter,
                sort = _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceSort.DueDate
            ).map { it.getString("ref") },
        )
        assertEquals(
            listOf("A", "C", "B"),
            _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
                rows, "", filter,
                sort = _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceSort.InvoiceDate
            ).map { it.getString("ref") },
        )
        assertEquals(
            listOf("B", "C", "A"),
            _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
                rows, "", filter,
                sort = _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceSort.ClientName
            ).map { it.getString("ref") },
        )
        assertEquals(
            listOf("A", "C", "B"),
            _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
                rows, "", filter,
                sort = _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceSort.DueDate,
                ascending = false,
            ).map { it.getString("ref") },
        )
    }

    @Test fun filtersOpenInvoicesByExactLocalDueDayAndAllowsClearing() {
        fun date(day: Int, hour: Int) = Calendar.getInstance().apply {
            clear(); set(2026, Calendar.NOVEMBER, day, hour, 0)
        }.timeInMillis
        val rows = listOf(
            JSONObject().put("ref", "A").put("status", "1").put("date_lim_reglement", date(3, 8) / 1000),
            JSONObject().put("ref", "B").put("status", "1").put("date_lim_reglement", date(4, 12) / 1000),
            JSONObject().put("ref", "C").put("status", "1").put("date_lim_reglement", JSONObject.NULL).put("date_limite", date(3, 20)),
            JSONObject().put("ref", "D").put("status", "1"),
            JSONObject().put("ref", "E").put("status", "2").put("duedate", date(3, 12) / 1000),
        )
        assertEquals(listOf("A", "C"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            rows,
            "",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Open,
            date(3, 12)
        ).map { it.getString("ref") })
        assertEquals(listOf("C"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            rows,
            "c",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Open,
            date(3, 12)
        ).map { it.getString("ref") })
        assertEquals(listOf("A", "C", "B", "D"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            rows,
            "",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Open
        ).map { it.getString("ref") })
        assertEquals(listOf("E"), _root_ide_package_.za.co.smbi.dolirest.invoices.filterInvoices(
            rows,
            "",
            _root_ide_package_.za.co.smbi.dolirest.invoices.InvoiceFilter.Paid,
            date(3, 12)
        ).map { it.getString("ref") })
    }

    @Test fun remainingAndOverdue() {
        assertEquals("10.50",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceRemaining(invoices[0])
        )
        assertEquals("—",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceRemaining(invoices[1])
        )
        val late = JSONObject("""{"status":"1","date_lim_reglement":"1000"}""")
        assertEquals("Overdue",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceBadgeLabel(late)
        )
        assertEquals("overdue",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceBadgeStatus(late)
        )
    }

    @Test fun invoiceListTitleUsesOnlyFirstLineWhenEnabled() {
        val invoice = JSONObject("""{"ref":"FA2026-0001","status":"1"}""")
        val lines = listOf(JSONObject("""{"desc":"BEDFRAME LARGE"}"""), JSONObject("""{"desc":"Other"}"""))
        assertEquals("FA2026-0001",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(invoice, lines, false)
        )
        assertEquals("FA2026-0001 (BEDFRAME)",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(invoice, lines, true)
        )
        assertEquals("FA2026-0001 (BED)",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(
                invoice,
                listOf(JSONObject("""{"description":" BED "}""")),
                true
            )
        )
        assertEquals("FA2026-0001",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(
                invoice,
                emptyList(),
                true
            )
        )
        assertEquals("FA2026-0001",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(
                invoice,
                listOf(JSONObject(), lines[1]),
                true
            )
        )
        assertEquals("FA2026-0001",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(invoice, null, true)
        )
        assertEquals("Invoice (1234567😀)",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(
                JSONObject("""{"status":"1"}"""),
                listOf(JSONObject("""{"desc":"1234567😀x"}""")),
                true
            )
        )
        assertEquals("FA-PAID",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(
                JSONObject("""{"ref":"FA-PAID","status":"2"}"""),
                lines,
                true
            )
        )
        assertEquals("FA-DRAFT",
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceListTitle(
                JSONObject("""{"ref":"FA-DRAFT","status":"0"}"""),
                lines,
                true
            )
        )
    }

    @Test fun payableInvoicesExcludesDraftPaidAndSettledInvoices() {
        val rows = invoices + JSONObject("""{"id":"4","ref":"FA-004","status":"1","total_ttc":"20"}""")
        val payments = listOf(JSONObject("""{"facid":"4","amount":"20"}"""))
        val payable =
            _root_ide_package_.za.co.smbi.dolirest.invoices.payableInvoices(rows, payments)
        assertEquals(listOf("1"), payable.map { it.invoice.getString("id") })
        assertEquals(10.5, payable.single().outstanding, 0.001)
    }
}

class InvoiceDetailsDataTest {
    @org.junit.Test
    fun lineAndOutstanding() {
        val line = org.json.JSONObject("""{"desc":"Widget","product_ref":"W1","qty":"2","subprice":"10","total_ttc":"23","tva_tx":"15.000"}""")
        val view = _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceLineView(line)
        org.junit.Assert.assertEquals("Widget", view.title)
        org.junit.Assert.assertEquals("W1 · Qty: 2 × 10.00 (+15% tax)", view.detail)
        org.junit.Assert.assertEquals("23.00", view.total)
        val inv = org.json.JSONObject("""{"id":"1","total_ttc":"50"}""")
        val pay = listOf(org.json.JSONObject("""{"facid":"1","amount":"20"}"""), org.json.JSONObject("""{"facid":"2","amount":"5"}"""))
        org.junit.Assert.assertEquals(30.0,
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceOutstanding(inv, pay), 0.001)
        assertEquals(15.0,
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceOutstanding(
                org.json.JSONObject("""{"id":"1","total_ttc":"50","totalpaid":"35"}"""), pay
            ), 0.001)
        assertEquals(0.0,
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceOutstanding(
                org.json.JSONObject("""{"id":"1","total_ttc":"50","totalpaid":"20","totaldeposits":"10","totalcreditnotes":"20"}"""),
                pay
            ), 0.001)
        org.junit.Assert.assertEquals(0.0,
            _root_ide_package_.za.co.smbi.dolirest.invoices.invoiceOutstanding(
                org.json.JSONObject("""{"remaintopay":"-3"}"""), pay
            ), 0.001)
    }
}
