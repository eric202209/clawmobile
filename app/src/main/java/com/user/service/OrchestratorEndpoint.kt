package com.user.service

import com.user.data.PrefsManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Address and key of the Orchestrator mobile API, for requests and both live streams. */
class OrchestratorEndpoint(
    private val serverUrl: () -> String,
    private val apiKey: () -> String
) {
    constructor(prefs: PrefsManager) : this(
        { prefs.orchestratorServerUrl },
        { prefs.orchestratorApiKey.ifBlank { prefs.gatewayToken } }
    )

    /** OkHttp opens a WebSocket on the http or https address of the server. */
    fun request(path: String, query: Map<String, Any?> = emptyMap()): Request.Builder =
        Request.Builder().url(url(path, query)).header("X-OpenClaw-API-Key", apiKey())

    private fun url(path: String, query: Map<String, Any?>): HttpUrl {
        val builder = "${serverRoot(serverUrl())}/api/v1/mobile".toHttpUrl().newBuilder()
        path.split('/').forEach { builder.addPathSegment(it) }
        query.forEach { (name, value) ->
            if (value != null && value.toString().isNotBlank()) {
                builder.addQueryParameter(name, value.toString())
            }
        }
        return builder.build()
    }

    companion object {
        /** The address may be entered with or without the API path. */
        fun serverRoot(address: String): String {
            val raw = address.trim().trimEnd('/')
            return listOf("/api/v1/mobile", "/api/v1", "/mobile")
                .firstOrNull { raw.endsWith(it) }
                ?.let { raw.removeSuffix(it) } ?: raw
        }

        fun isValid(address: String): Boolean = serverRoot(address).toHttpUrlOrNull() != null
    }
}
