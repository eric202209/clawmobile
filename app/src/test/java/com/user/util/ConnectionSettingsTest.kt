package com.user.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSettingsTest {
    private fun gateway(token: String, required: Boolean, host: String = "localhost") =
        GatewaySettingsValidator.validate(host, "8080", token, useHttps = false, tokenRequired = required)

    @Test
    fun orchestratorAloneNeedsNoGatewayToken() {
        assertTrue(gateway("", required = false) is ValidationResult.Valid)
        assertEquals(ValidationResult.NotUsed, gateway("", required = false, host = ""))
        val problems = GatewaySettingsValidator.orchestratorProblems("https://box:8080", "key", "")
        assertNull(problems.url)
        assertNull(problems.key)
    }

    @Test
    fun theGatewayStillNeedsItsToken() {
        val result = gateway("", required = true) as ValidationResult.Invalid
        assertEquals("Enter a Gateway Token, or an Orchestrator address below", result.tokenError)
        assertTrue(gateway("token", required = false, host = "") is ValidationResult.Invalid)
    }

    @Test
    fun orchestratorNeedsAnAddressWithASchemeAndAKey() {
        val noScheme = GatewaySettingsValidator.orchestratorProblems("192.168.1.4:8080", "key", "")
        assertEquals("Enter an address that starts with https:// or http://", noScheme.url)
        assertEquals("Enter the Orchestrator API key",
            GatewaySettingsValidator.orchestratorProblems("http://box:8080", "", "").key)
        // The Gateway token can be the shared key.
        assertNull(GatewaySettingsValidator.orchestratorProblems("http://box:8080", "", "token").key)
        assertEquals(GatewaySettingsValidator.OrchestratorProblems(),
            GatewaySettingsValidator.orchestratorProblems("", "", ""))
    }
}
