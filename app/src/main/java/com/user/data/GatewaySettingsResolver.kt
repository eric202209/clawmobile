package com.user.data

import android.content.Context

object GatewaySettingsResolver {
    fun resolve(prefs: PrefsManager): BackendSettings =
        BackendSettings.parseUrl(prefs.serverUrl).copy(token = prefs.gatewayToken)

    fun resolveProviderStatusSources(context: Context): List<BackendSettings> {
        val prefs = PrefsManager(context)
        val sources = mutableListOf<BackendSettings>()

        resolve(prefs).takeIf { it.token.isNotBlank() }?.let { sources += it }

        val orchestratorToken = prefs.orchestratorApiKey.ifBlank { prefs.gatewayToken }
        if (prefs.orchestratorServerUrl.isNotBlank() && orchestratorToken.isNotBlank()) {
            sources += BackendSettings.parseUrl(prefs.orchestratorServerUrl)
                .copy(token = orchestratorToken)
        }

        return sources.distinctBy { "${it.baseUrl}|${it.token}" }
    }
}
