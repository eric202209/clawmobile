package com.user.data

import java.net.URI

data class BackendSettings(
    val host: String = "localhost",
    val port: Int = 8080,
    val token: String = "",
    val useHttps: Boolean = false
) {
    val baseUrl: String
        get() = "${if (useHttps) "https" else "http"}://$host:$port"

    companion object {
        fun parseUrl(rawUrl: String): BackendSettings {
            val normalized = rawUrl.trim().ifBlank { "http://localhost:8080" }
            val withScheme = if ("://" in normalized) normalized else "http://$normalized"
            val uri = URI(withScheme)
            val useHttps = uri.scheme.equals("https", ignoreCase = true)
            val host = uri.host ?: normalized.substringBefore(":").substringBefore("/")
            val port = when {
                uri.port > 0 -> uri.port
                useHttps -> 443
                else -> 80
            }
            return BackendSettings(host = host, port = port, useHttps = useHttps)
        }
    }
}
