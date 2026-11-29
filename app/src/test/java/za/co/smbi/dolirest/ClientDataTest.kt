package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ClientDataTest {
    private fun row(json: String) = JSONObject(json)
    private val rows = listOf(
        row("""{"id":"2","name":"bravo","client":"1","fournisseur":"0","town":"Paris","state_id":"7"}"""),
        row("""{"id":"1","name":"Alpha","client":"0","fournisseur":"1","address":"1 Main St"}"""),
        row("""{"id":"3","name":"Charlie","client":"3","fournisseur":"1"}"""),
    )

    @Test fun filtersByPartyAndSortsCaseInsensitively() {
        assertEquals(listOf("bravo", "Charlie"), filterClients(rows, "", "", PartyFilter.Customers).map { clientName(it) })
        assertEquals(listOf("Alpha", "Charlie"), filterClients(rows, "", "", PartyFilter.Suppliers).map { clientName(it) })
        assertEquals(listOf("Alpha", "bravo", "Charlie"), filterClients(rows, "", "", PartyFilter.All).map { clientName(it) })
    }

    @Test fun searchesFieldsAndState() {
        assertEquals(listOf("Alpha"), filterClients(rows, "main", "", PartyFilter.All).map { clientName(it) })
        assertEquals(listOf("bravo"), filterClients(rows, "", "7", PartyFilter.All).map { clientName(it) })
    }

    @Test fun typeLabels() {
        assertEquals("Customer", clientType(rows[0]))
        assertEquals("Supplier", clientType(rows[1]))
        assertEquals("Customer · Supplier", clientType(rows[2]))
    }
}
