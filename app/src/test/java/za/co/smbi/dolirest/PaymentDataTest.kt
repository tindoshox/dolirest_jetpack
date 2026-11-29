package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class PaymentDataTest {
    private fun ts(y: Int, m: Int, d: Int) =
        Calendar.getInstance().apply { clear(); set(y, m, d, 12, 0) }.timeInMillis / 1000

    @Test
    fun maxPaymentRowIdSupportsDolibarrIdFields() {
        val payments = listOf(
            JSONObject("""{"id":"12"}"""),
            JSONObject("""{"rowid":"19"}"""),
            JSONObject("""{"id":"7","rowid":"20"}"""),
        )
        assertEquals(19L, SyncService.maxPaymentRowId(payments))
    }

    @Test
    fun monthFilterTotalsAndSort() {
        val rows = listOf(
            JSONObject("""{"id":"1","datep":${ts(2026, 10, 5)},"amount":"10.5","socid":"7","facid":"3"}"""),
            JSONObject("""{"id":"2","datep":${ts(2026, 10, 20)},"amount":"4"}"""),
            JSONObject("""{"id":"3","datep":${ts(2026, 9, 1)},"amount":"99"}"""),
        )
        val related = withPaymentRelations(rows, listOf(JSONObject("""{"id":"7","name":"Acme"}""")),
            listOf(JSONObject("""{"id":"3","ref":"FA-3"}""")))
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
}
