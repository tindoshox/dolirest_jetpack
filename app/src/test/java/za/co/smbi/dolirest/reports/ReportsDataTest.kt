package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import za.co.smbi.dolirest.quotations.QuotationFilter
import za.co.smbi.dolirest.quotations.filterQuotations
import za.co.smbi.dolirest.quotations.quotationDocumentPath
import za.co.smbi.dolirest.quotations.quotationDraftPayload
import za.co.smbi.dolirest.reports.ReportDefinition
import za.co.smbi.dolirest.reports.activeRows
import za.co.smbi.dolirest.reports.reportDateText
import za.co.smbi.dolirest.reports.reportPeriods
import za.co.smbi.dolirest.workspace.ApiException
import java.util.Calendar

class ReportsDataTest {
    @Test fun requestOnlyIncludesUsedParameters() {
        val sales = ReportDefinition.all.first { it.id == "sales" }
        val body = sales.request(groupId = "3", fromDate = "2026-01-01", toDate = "2026-01-31", fromPeriod = "Jan-2026")
        assertEquals("sales", body.getString("reportid"))
        assertEquals("3", body.getString("groupid"))
        assertEquals("2026-01-31", body.getString("enddate"))
        assertFalse(body.has("startperiod"))
    }

    @Test fun periodsStartAtCurrentMonth() {
        val now = Calendar.getInstance().apply { clear(); set(2026, Calendar.MARCH, 31) }
        val periods = reportPeriods(now)
        assertEquals(25, periods.size)
        assertEquals("Mar-2026", periods.first())
        assertEquals("Mar-2024", periods.last())
    }

    @Test fun dateFormat() {
        val c = Calendar.getInstance().apply { clear(); set(2026, Calendar.FEBRUARY, 5) }
        assertEquals("2026-02-05", reportDateText(c.timeInMillis))
    }
}

class ActiveRowsTest {
    @Test fun dropsInactiveStates() {
        val rows = listOf(
            org.json.JSONObject("""{"id":"1","active":"1"}"""),
            org.json.JSONObject("""{"id":"2","active":"0"}"""),
            org.json.JSONObject("""{"id":"3","active":false}"""),
            org.json.JSONObject("""{"id":"4"}"""),
        )
        assertEquals(listOf("1", "4"), activeRows(rows).map { it.getString("id") })
    }
}

class QuotationDataTest {
    private fun q(status: String, ref: String, name: String = "") =
        org.json.JSONObject().put("status", status).put("ref", ref).put("thirdparty_name", name)

    @Test fun filtersByStatusAndSearch() {
        val rows = listOf(q("0", "PR1", "Acme"), q("1", "PR2", "Beta"), q("3", "PR3"), q("4", "PR4"))
        assertEquals(listOf("PR3", "PR4"), filterQuotations(rows, "", QuotationFilter.Closed).map { it.getString("ref") })
        assertEquals(listOf("PR2"), filterQuotations(rows, "beta", QuotationFilter.All).map { it.getString("ref") })
    }

    @Test fun documentPath() {
        assertEquals("PR1/PR1.pdf", quotationDocumentPath(q("1", "PR1")))
        org.junit.Assert.assertThrows(ApiException::class.java) {
            quotationDocumentPath(
                q(
                    "1",
                    ""
                )
            )
        }
    }

    @Test fun draftPayload() {
        val c = Calendar.getInstance().apply { clear(); set(2026, Calendar.JANUARY, 2) }.timeInMillis
        val body = quotationDraftPayload("7", c, c, " X ", listOf(JSONObject().put("desc", "a")))
        assertEquals(7, body.getInt("socid"))
        assertEquals("2026-01-02", body.getString("date"))
        assertEquals("X", body.getString("ref_client"))
        org.junit.Assert.assertThrows(ApiException::class.java) {
            quotationDraftPayload(
                "7",
                c,
                c,
                "",
                emptyList()
            )
        }
    }
}

class StatementDataTest {
    @Test fun payloadAndFileName() {
        val c = Calendar.getInstance().apply { clear(); set(2026, Calendar.JANUARY, 1) }.timeInMillis
        val e = Calendar.getInstance().apply { clear(); set(2026, Calendar.DECEMBER, 31) }.timeInMillis
        val p = statementPayload("12", c, e)
        assertEquals("12", p.getString("socid"))
        assertEquals("2026-01-01", p.getString("startdate"))
        assertEquals("2026-12-31", p.getString("enddate"))
        org.junit.Assert.assertThrows(ApiException::class.java) { statementPayload("12", e, c) }
        assertEquals("s_1.pdf", statementFileName("""{"filename":"s 1.pdf"}""", "x.pdf"))
        assertEquals("x.pdf", statementFileName("nope", "x.pdf"))
    }
}
