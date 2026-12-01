package za.co.smbi.dolirest

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import za.co.smbi.dolirest.clients.ClientDraft
import za.co.smbi.dolirest.clients.PartyKind
import za.co.smbi.dolirest.clients.clientPayload
import za.co.smbi.dolirest.clients.possibleClientDuplicates
import za.co.smbi.dolirest.clients.resolveCountryId
import za.co.smbi.dolirest.clients.statesForCountry
import za.co.smbi.dolirest.clients.suggestLocationValues
import za.co.smbi.dolirest.clients.validateClientEmail
import za.co.smbi.dolirest.clients.validateClientName

class ClientFormDataTest {
    @Test
    fun possibleClientDuplicatesUseNameSimilarityAndExactContactsNotLocationAlone() {
        val rows = listOf(
            JSONObject("""{"id":"1","name":"Sibusiso Dlomo","address":"Same street","town":"Cape Town","phone":"071 111 1111","email":"one@example.com"}"""),
            JSONObject("""{"id":"2","name":"Sbusiso Dlomo","address":"Old address","town":"Cape Town"}"""),
            JSONObject("""{"id":"3","name":"Unrelated Person","address":"Same street","town":"Cape Town"}"""),
            JSONObject("""{"id":"4","name":"Other Person","email":"NEW@example.com"}"""),
            JSONObject("""{"id":"5","name":"Someone Else","phone_mobile":"082 222 3333"}"""),
        )
        val draft = ClientDraft(
            name = "Sibusiso Dlomo", address = "New address", town = "Cape Town",
            phone = "0711111111", mobile = "082 222 3333", email = "new@example.com",
        )

        val matches = possibleClientDuplicates(rows, draft).associateBy { it.client.getString("id") }

        assertEquals(setOf("1", "2", "4", "5"), matches.keys)
        assertTrue(matches["1"]!!.reasons.any { it.contains("name matches") })
        assertTrue(matches["1"]!!.reasons.any { it.contains("phone number matches") })
        assertTrue(matches["2"]!!.reasons.single().contains("very similar"))
        assertTrue(matches["4"]!!.reasons.single().contains("email address"))
        assertTrue(matches["5"]!!.reasons.single().contains("phone number"))
    }

    @Test
    fun payloadMatchesOriginal() {
        val body = clientPayload(
            ClientDraft(
                name = " Acme ",
                countryId = "193",
                kind = PartyKind.Supplier
            )
        )
        assertEquals("Acme", body.getString("name"))
        assertEquals(193, body.getInt("country_id"))
        assertTrue(body.isNull("state_id"))
        assertEquals(0, body.getInt("client"))
        assertEquals(1, body.getInt("fournisseur"))
        val both = clientPayload(ClientDraft(kind = PartyKind.Both))
        assertEquals(1, both.getInt("client")); assertEquals(1, both.getInt("fournisseur"))
        assertEquals(0, clientPayload(ClientDraft()).getInt("fournisseur"))
    }

    @Test
    fun validation() {
        assertNotNull(validateClientName("  "))
        assertNull(validateClientEmail(""))
        assertNull(validateClientEmail("a@b.co"))
        assertNotNull(validateClientEmail("nope"))
    }

    @Test
    fun statesFilteredByCountry() {
        val countries = listOf(JSONObject("""{"id":"1","code":"ZA"}"""), JSONObject("""{"id":"2","code":"US"}"""))
        val states = listOf(JSONObject("""{"id":"10","nom":"Gauteng","fk_pays":"1"}"""),
            JSONObject("""{"id":"20","nom":"Texas","country_code":"US"}"""))
        assertEquals(listOf("10"), statesForCountry(states, countries, "1").map { it.getString("id") })
        assertEquals(listOf("20"), statesForCountry(states, countries, "2").map { it.getString("id") })
        assertEquals(2, statesForCountry(states, countries, "").size)
        assertEquals("2", resolveCountryId(countries, "us"))
    }

    @Test
    fun locationSuggestions() {
        val values = listOf("Johannesburg", "Johanesburg", "Pretoria", "Port Elizabeth")
        assertEquals(listOf("Pretoria"), suggestLocationValues("pret", values))
        assertEquals(listOf("Johannesburg", "Johanesburg"),
            suggestLocationValues("johannesburg", values)
        )
        assertTrue(suggestLocationValues("", values).isEmpty())
    }
}
