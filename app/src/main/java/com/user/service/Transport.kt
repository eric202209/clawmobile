package com.user.service

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * The connection rules for everything the app sends with a key or token.
 *
 * - https and wss are always allowed; certificates are checked by the platform.
 * - Without encryption, only this phone itself (a tunnel or an emulator) is
 *   reached without asking. Any other address needs the user's permission,
 *   also a private one: a private address says nothing about encryption.
 * - A redirect is not followed, so https never becomes http and a key never
 *   goes to another server.
 */
object Transport {
    /** Whether the user allowed this origin; set at the start of the app. */
    @Volatile
    var unencryptedAllowed: (origin: String) -> Boolean = { false }

    val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val url = chain.request().url
            if (needsPermission(url) && !unencryptedAllowed(origin(url))) {
                throw UnencryptedConnectionException(origin(url))
            }
            chain.proceed(chain.request())
        }
        .build()

    fun needsPermission(url: HttpUrl): Boolean = !url.isHttps && !isThisPhone(url.host)

    fun origin(url: HttpUrl): String =
        HttpUrl.Builder().scheme(url.scheme).host(url.host).port(url.port).build()
            .toString().trimEnd('/')

    /** The origins among [urls] that need the user's permission. */
    fun unencryptedOrigins(urls: List<String>): Set<String> =
        urls.mapNotNull { it.toHttpUrlOrNull() }.filter(::needsPermission).map(::origin).toSet()

    private fun isThisPhone(host: String): Boolean =
        host == "localhost" || host == "::1" || Regex("""127\.\d+\.\d+\.\d+""").matches(host)
}

class UnencryptedConnectionException(origin: String) : IOException(
    "The connection to $origin is not encrypted and not allowed yet. Tap Save in Settings and allow it, or use https."
)
