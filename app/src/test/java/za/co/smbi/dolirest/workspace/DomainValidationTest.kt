package za.co.smbi.dolirest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import za.co.smbi.dolirest.workspace.DolibarrApi

class DomainValidationTest {
    @Test
    fun acceptsDomainAndOptionalPort() {
        assertEquals("crm.example.com", DolibarrApi.validateDomain("crm.example.com"))
        assertEquals("crm.example.com:8443", DolibarrApi.validateDomain("crm.example.com:8443"))
    }

    @Test
    fun rejectsUrlsPathsCredentialsAndInvalidPorts() {
        listOf("", "https://crm.example.com", "crm.example.com/api", "user@crm.example.com",
            "crm.example.com?key=x", "crm.example.com:99999", "crm.example.com:", "crm example.com")
            .forEach { input ->
                assertThrows(input, IllegalArgumentException::class.java) {
                    DolibarrApi.validateDomain(input)
                }
            }
    }

    @Test
    fun usesHttpOnlyForLocalHostsInDebug() {
        assertEquals("http", DolibarrApi.schemeFor("10.0.2.2:8080", debug = true))
        assertEquals("http", DolibarrApi.schemeFor("localhost", debug = true))
        assertEquals("https", DolibarrApi.schemeFor("crm.example.com", debug = true))
        assertEquals("https", DolibarrApi.schemeFor("10.0.2.2:8080", debug = false))
    }
}
