package com.user.util

import com.user.data.BackendSettings
import com.user.service.OrchestratorEndpoint

object GatewaySettingsValidator {
    /** Without a token the Gateway is not used; that is enough when Orchestrator is. */
    fun validate(
        host: String,
        portText: String,
        token: String,
        useHttps: Boolean,
        tokenRequired: Boolean = true
    ): ValidationResult {
        val cleanHost = host
            .trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')

        val port = portText.trim().toIntOrNull()

        return when {
            !tokenRequired && token.isBlank() && cleanHost.isBlank() -> ValidationResult.NotUsed
            cleanHost.isBlank() -> ValidationResult.Invalid(hostError = "Host is required")
            cleanHost.any { it.isWhitespace() } ||
                cleanHost.contains("/") ||
                cleanHost.contains(":") -> ValidationResult.Invalid(hostError = "Enter a host name or IP only")
            port == null || port !in 1..65535 -> ValidationResult.Invalid(portError = "Use 1-65535")
            tokenRequired && token.isBlank() -> ValidationResult.Invalid(tokenError = "Enter a Gateway Token, or an Orchestrator address below")
            else -> ValidationResult.Valid(
                BackendSettings(
                    host = cleanHost,
                    port = port,
                    token = token.trim(),
                    useHttps = useHttps
                )
            )
        }
    }

    data class OrchestratorProblems(val url: String? = null, val key: String? = null)

    fun orchestratorProblems(url: String, key: String, gatewayToken: String): OrchestratorProblems = when {
        url.isBlank() -> OrchestratorProblems()
        !OrchestratorEndpoint.isValid(url) ->
            OrchestratorProblems(url = "Enter an address that starts with https:// or http://")
        key.isBlank() && gatewayToken.isBlank() ->
            OrchestratorProblems(key = "Enter the Orchestrator API key")
        else -> OrchestratorProblems()
    }
}

sealed class ValidationResult {
    object NotUsed : ValidationResult()
    data class Valid(val settings: BackendSettings) : ValidationResult()
    data class Invalid(
        val hostError: String? = null,
        val portError: String? = null,
        val tokenError: String? = null
    ) : ValidationResult()
}
