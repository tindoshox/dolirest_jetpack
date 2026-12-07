package za.co.smbi.dolirest

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import za.co.smbi.dolirest.payments.PaymentMonth
import za.co.smbi.dolirest.payments.capturePaymentAndUpdateDueDate
import za.co.smbi.dolirest.payments.invoicePaymentRows
import za.co.smbi.dolirest.payments.mergePaymentRange
import za.co.smbi.dolirest.payments.nextMonthDueDate
import za.co.smbi.dolirest.payments.paymentCustomer
import za.co.smbi.dolirest.payments.paymentCustomerAddress
import za.co.smbi.dolirest.payments.paymentDate
import za.co.smbi.dolirest.payments.paymentMillis
import za.co.smbi.dolirest.payments.paymentMonthLabel
import za.co.smbi.dolirest.payments.paymentNumber
import za.co.smbi.dolirest.payments.paymentRangeQuery
import za.co.smbi.dolirest.payments.paymentType
import za.co.smbi.dolirest.payments.paymentTypeLabel
import za.co.smbi.dolirest.payments.possiblePaymentDuplicates
import za.co.smbi.dolirest.payments.paymentsInMonth
import za.co.smbi.dolirest.payments.shiftPaymentMonth
import za.co.smbi.dolirest.payments.totalPaymentAmount
import za.co.smbi.dolirest.payments.withPaymentRelations
import za.co.smbi.dolirest.workspace.ApiException
import java.util.Calendar

class PaymentDataTest {
    @Test
    fun possibleDuplicatesIncludeUsedNumberAndSameCustomerDateOrNumber() {
        val date = Calendar.getInstance().apply { clear(); set(2026, Calendar.NOVEMBER, 29, 12, 0) }.timeInMillis
        val rows = listOf(
            JSONObject("""{"id":"1","socid":"7","num_payment":"1234","datep":${date / 1000},"amount":"10"}"""),
            JSONObject("""{"id":"2","socid":"7","num_payment":"5678","datep":${date / 1000},"amount":"20"}"""),
            JSONObject("""{"id":"3","socid":"8","num_payment":"9999","datep":${date / 1000},"amount":"30"}"""),
            JSONObject("""{"id":"4","socid":"8","num_payment":"1234","datep":${date / 1000 - 86400},"amount":"40"}"""),
            JSONObject("""{"id":"5","socid":"7","num_payment":"1234","datep":${date / 1000 - 86400},"amount":"50"}"""),
            JSONObject("""{"id":"6","socid":"7","num_payment":"8765","datep":${date / 1000 - 86400},"amount":"60"}"""),
        )

        val matches = possiblePaymentDuplicates(rows, "7", date, "1234").associateBy { it.payment.getString("id") }
        assertEquals(setOf("1", "2", "4", "5"), matches.keys)
        assertEquals(3, matches["1"]!!.reasons.size)
        assertTrue(matches["2"]!!.reasons.single().contains("on this date"))
        assertEquals("This payment number has already been used.", matches["4"]!!.reasons.single())
        assertEquals(2, matches["5"]!!.reasons.size)
        assertTrue(matches["5"]!!.reasons.any { it.contains("customer already has a payment with this number") })
    }

    @Test
    fun paymentRangeUsesCalendarMonthsAndEncodedDateFilters() {
        val january = PaymentMonth(2027, 0)
        assertEquals(PaymentMonth(2026, 11), shiftPaymentMonth(january, -1))
        assertEquals(PaymentMonth(2027, 1), shiftPaymentMonth(january, 1))
        val query = java.net.URLDecoder.decode(
            paymentRangeQuery(
                shiftPaymentMonth(january, -1),
                shiftPaymentMonth(january, 1)
            ), "UTF-8")
        assertTrue(query.contains("(t.datep:>=:'2026-12-01') and (t.datep:<:'2027-02-01')"))
    }

    @Test
    fun replacingMonthRangePreservesOlderAndUnknownDatesAndDeduplicatesUpdates() {
        val first = PaymentMonth(2026, Calendar.NOVEMBER)
        val end = shiftPaymentMonth(first, 1)
        fun date(month: Int, day: Int) = Calendar.getInstance().apply {
            clear(); set(2026, month, day, 12, 0)
        }.timeInMillis / 1000
        val cached = listOf(
            JSONObject().put("id", "1").put("date", date(Calendar.OCTOBER, 3)),
            JSONObject().put("id", "2").put("date", date(Calendar.NOVEMBER, 3)),
            JSONObject().put("id", "3").put("date", date(Calendar.NOVEMBER, 4)),
            JSONObject().put("id", "4"),
        )
        val fresh = listOf(
            JSONObject().put("id", "2").put("date", date(Calendar.NOVEMBER, 3)).put("amount", 20),
            JSONObject().put("id", "5").put("datepaye", date(Calendar.NOVEMBER, 5)),
        )
        val merged = mergePaymentRange(cached, fresh, first, end)
        assertEquals(listOf("1", "4", "2", "5"), merged.map { it.getString("id") })
        assertEquals(20, merged[2].getInt("amount"))
        assertEquals(date(Calendar.NOVEMBER, 5) * 1000, paymentMillis(fresh[1]))
        assertEquals(listOf("1", "4"), mergePaymentRange(cached, emptyList(), first, end).map { it.getString("id") })
    }

    @Test
    fun nextMonthDueDateClampsShortMonthsAndPreservesLocalDay() {
        fun date(year: Int, month: Int, day: Int) = Calendar.getInstance().apply {
            clear(); set(year, month, day, 12, 0)
        }.timeInMillis
        assertEquals(date(2026, Calendar.DECEMBER, 3),
            nextMonthDueDate(date(2026, Calendar.NOVEMBER, 3))
        )
        assertEquals(date(2027, Calendar.JANUARY, 31),
            nextMonthDueDate(date(2026, Calendar.DECEMBER, 31))
        )
        assertEquals(date(2027, Calendar.FEBRUARY, 28),
            nextMonthDueDate(date(2027, Calendar.JANUARY, 31))
        )
        assertEquals(date(2028, Calendar.FEBRUARY, 29),
            nextMonthDueDate(date(2028, Calendar.JANUARY, 31))
        )
    }

    @Test
    fun paymentIsSubmittedBeforeDueDateUpdateAndPartialFailureIsReported() {
        val requests = mutableListOf<Triple<String, String, JSONObject>>()
        val payload = JSONObject().put("amount", 10)
        val dueDate = 1_800_000_000_000L
        val failure = ApiException("Update failed")
        val error = capturePaymentAndUpdateDueDate("42", payload, dueDate) { method, path, body ->
            requests += Triple(method, path, body)
            if (method == "PUT") throw failure
            "ok"
        }
        assertEquals(failure, error)
        assertEquals(listOf("POST", "PUT"), requests.map { it.first })
        assertEquals("invoices/paymentsdistributed", requests[0].second)
        assertEquals(payload, requests[0].third)
        assertEquals("invoices/42", requests[1].second)
        assertEquals(dueDate / 1000, requests[1].third.getLong("date_lim_reglement"))
        assertEquals(null,
            capturePaymentAndUpdateDueDate("42", payload, dueDate) { _, _, _ -> "ok" })

        requests.clear()
        try {
            capturePaymentAndUpdateDueDate("42", payload, dueDate) { method, path, body ->
                requests += Triple(method, path, body)
                throw ApiException("Payment failed")
            }
            org.junit.Assert.fail("Expected payment failure")
        } catch (_: ApiException) {
            assertEquals(listOf("POST"), requests.map { it.first })
        }
    }

    @Test
    fun paymentTypeLabelsPreferPaymentLabelThenDictionaryCodeOrId() {
        val types = listOf(
            JSONObject("""{"id":"4","code":"CB","label":"Bank card"}"""),
            JSONObject("""{"id":"5","code":"CHQ","libelle":"Cheque"}"""),
        )
        assertEquals("Custom label",
            paymentTypeLabel(JSONObject("""{"type":"CB","type_label":"Custom label"}"""), types)
        )
        assertEquals("Bank card", paymentTypeLabel(JSONObject("""{"type":"cb"}"""), types))
        assertEquals("Cheque", paymentTypeLabel(JSONObject("""{"fk_paiement":"5"}"""), types))
        assertEquals(null, paymentTypeLabel(JSONObject("""{"type":"unknown"}"""), types))
    }

    @Test
    fun invoicePaymentsIncludeCreditsAndDiscountsAndPreserveCachedPaymentIds() {
        val cached = listOf(
            JSONObject("""{"id":"42","facid":"1","ref":"PAY-1","socid":"8"}"""),
            JSONObject("""{"id":"43","facid":"2","ref":"PAY-2"}"""),
        )
        val response = JSONArray("""[
            {"typeline":"payment","ref":"PAY-1","amount":"12.50","num":"X","type":"CB"},
            {"typeline":"payment","ref":"PAY-3","amount":"5","num":"Y"},
            {"typeline":"creditnote","ref":"CREDIT","amount":"99"},
            {"typeline":"discount","ref":"DISCOUNT","amount":"4.50"},
            {"typeline":"deposit","ref":"DEPOSIT","amount":"3"}
        ]""")
        val rows = invoicePaymentRows(response, "1", cached)
        assertEquals(5, rows.size)
        assertEquals("42", rows[0].getString("id"))
        assertEquals("8", rows[0].getString("socid"))
        assertEquals("1", rows[1].getString("facid"))
        assertEquals("X", paymentNumber(rows[0]))
        assertEquals("CB", paymentType(rows[0]))
        assertEquals("Credit Note", paymentType(rows[2]))
        assertEquals("Discount", paymentType(rows[3]))
        assertEquals("Deposit", paymentType(rows[4]))
        assertEquals(124.0, totalPaymentAmount(rows), 0.001)
    }

    @Test
    fun invalidInvoicePaymentsAreRejected() {
        val inputs = listOf(
            JSONObject(),
            JSONArray("""[{"typeline":"payment","amount":"bad"}]"""),
            JSONArray("""[{"typeline":"unknown","amount":2}]"""),
            JSONArray("""[null]"""),
        )
        inputs.forEach { input ->
            try {
                invoicePaymentRows(input, "1", emptyList())
                org.junit.Assert.fail("Expected invalid payment response to fail")
            } catch (_: ApiException) {
            }
        }
    }

    private fun ts(y: Int, m: Int, d: Int) =
        Calendar.getInstance().apply { clear(); set(y, m, d, 12, 0) }.timeInMillis / 1000

    @Test
    fun monthFilterTotalsAndSort() {
        val rows = listOf(
            JSONObject("""{"id":"1","datep":${ts(2026, 10, 5)},"amount":"10.5","socid":"7","facid":"3"}"""),
            JSONObject("""{"id":"2","datep":${ts(2026, 10, 20)},"amount":"4"}"""),
            JSONObject("""{"id":"3","datep":${ts(2026, 9, 1)},"amount":"99"}"""),
        )
        val related = withPaymentRelations(
            rows, listOf(JSONObject("""{"id":"7","name":"Acme"}""")),
            listOf(JSONObject("""{"id":"3","ref":"FA-3"}"""))
        )
        assertEquals(listOf("2", "1", "3"), related.map { it.getString("id") })
        assertEquals("Acme", paymentCustomer(related[1]))
        assertEquals("Customer unavailable", paymentCustomer(related[0]))
        val nov = paymentsInMonth(related, PaymentMonth(2026, 10))
        assertEquals(2, nov.size)
        assertEquals(14.5, totalPaymentAmount(nov), 0.001)
        assertEquals("05/11/2026", paymentDate(related[1]))
        assertEquals("_", paymentType(rows[0]))
        assertEquals("November 2026", paymentMonthLabel(PaymentMonth(2026, 10)))
    }

    @Test
    fun paymentsSortByPaymentDateThenCreationDateAndIdNewestFirst() {
        val day = ts(2026, 10, 5)
        val rows = listOf(
            JSONObject("""{"id":"100","datep":$day,"date_creation":${day + 60}}"""),
            JSONObject("""{"id":"2","datep":$day,"date_creation":${day + 120}}"""),
            JSONObject("""{"id":"10","datep":$day,"date_creation":${day + 120}}"""),
            JSONObject("""{"id":"300","datep":${day - 86400}}"""),
            JSONObject("""{"id":"400"}"""),
            JSONObject("""{"id":"1","datep":${day + 86400}}"""),
        )
        val related = withPaymentRelations(rows, emptyList(), emptyList())
        assertEquals(listOf("1", "10", "2", "100", "300", "400"), related.map { it.getString("id") })
        assertEquals(listOf("1", "10", "2", "100", "300"),
            paymentsInMonth(related, PaymentMonth(2026, 10)).map { it.getString("id") })
    }

    @Test
    fun paymentRelationsIncludeCustomerAddressAndTown() {
        val clients = listOf(JSONObject("""{"id":"7","name":"Acme","address":"12 Main Street","town":"Paris"}"""))
        val invoices = listOf(JSONObject("""{"id":"3","socid":"7","ref":"FA-3"}"""))
        val payments = listOf(
            JSONObject("""{"id":"1","socid":"7"}"""),
            JSONObject("""{"id":"2","facid":"3"}"""),
            JSONObject("""{"id":"3","socid":"99"}"""),
        )
        val rows = withPaymentRelations(payments, clients, invoices)
        assertEquals("Acme", paymentCustomer(rows[0]))
        assertEquals("12 Main Street, Paris", paymentCustomerAddress(rows[0]))
        assertEquals("Acme", paymentCustomer(rows[1]))
        assertEquals("12 Main Street, Paris", paymentCustomerAddress(rows[1]))
        assertEquals("Customer 99", paymentCustomer(rows[2]))
        assertEquals("", paymentCustomerAddress(rows[2]))
        assertEquals("Town", paymentCustomerAddress(JSONObject("""{"customer_town":"Town"}""")))
    }
}
