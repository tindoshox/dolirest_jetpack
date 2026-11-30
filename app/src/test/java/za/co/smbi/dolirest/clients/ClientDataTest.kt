package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import za.co.smbi.dolirest.clients.PartyFilter
import za.co.smbi.dolirest.clients.clientName
import za.co.smbi.dolirest.clients.clientType
import za.co.smbi.dolirest.clients.filterClients

class ClientDataTest {
    private fun row(json: String) = JSONObject(json)
    private val rows = listOf(
        row("""{"id":"2","name":"bravo","client":"1","fournisseur":"0","town":"Paris","state_id":"7"}"""),
        row("""{"id":"1","name":"Alpha","client":"0","fournisseur":"1","address":"1 Main St"}"""),
        row("""{"id":"3","name":"Charlie","client":"3","fournisseur":"1"}"""),
    )

    @Test fun filtersByPartyAndSortsCaseInsensitively() {
        assertEquals(listOf("bravo", "Charlie"), filterClients(
            rows,
            "",
            "",
            PartyFilter.Customers
        ).map { clientName(it) })
        assertEquals(listOf("Alpha", "Charlie"), filterClients(
            rows,
            "",
            "",
            PartyFilter.Suppliers
        ).map { clientName(it) })
        assertEquals(listOf("Alpha", "bravo", "Charlie"), filterClients(
            rows,
            "",
            "",
            PartyFilter.All
        ).map { clientName(it) })
    }

    @Test fun searchesFieldsAndState() {
        assertEquals(listOf("Alpha"), filterClients(
            rows,
            "main",
            "",
            PartyFilter.All
        ).map { clientName(it) })
        assertEquals(listOf("bravo"), filterClients(
            rows,
            "",
            "7",
            PartyFilter.All
        ).map { clientName(it) })
    }

    @Test fun searchesAddressTownAndEveryPhoneField() {
        val client = row("""{
            "id":"1","name":"Acme","client":"1","state_id":"7",
            "address":"12 Main Street","address_line1":"First","address_line2":"Second",
            "address_line3":"Third","town":"Cape Town","city":"Durban",
            "phone":"111-1234","tel":"222-1234","phone_mobile":"333-1234",
            "mobile":"444-1234","mobile_phone":"555-1234","fax":"666-1234"
        }""")
        val queries = listOf("MAIN", "first", "second", "third", "cape", "durban",
            "111", "222", "333", "444", "555", "666")
        queries.forEach { query ->
            assertEquals("Searching for $query", listOf(client),
                filterClients(listOf(client), " $query ", "7", PartyFilter.Customers)
            )
            assertEquals("State filter for $query", emptyList<JSONObject>(),
                filterClients(listOf(client), query, "8", PartyFilter.Customers)
            )
            assertEquals("Party filter for $query", emptyList<JSONObject>(),
                filterClients(listOf(client), query, "", PartyFilter.Suppliers)
            )
        }
        assertEquals(emptyList<JSONObject>(),
            filterClients(listOf(client), "not present", "", PartyFilter.All)
        )
    }

    @Test fun typeLabels() {
        assertEquals("Customer", clientType(rows[0]))
        assertEquals("Supplier", clientType(rows[1]))
        assertEquals("Customer · Supplier", clientType(rows[2]))
    }
}
