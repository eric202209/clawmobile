package com.user.service

import com.user.data.BackendSettings
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TransportTest {
    private val server = MockWebServer()

    @Before
    fun start() {
        server.start()
        Transport.unencryptedAllowed = { false }
    }

    @After
    fun stop() {
        Transport.unencryptedAllowed = { false }
        server.shutdown()
    }

    private fun asks(url: String) = Transport.needsPermission(url.toHttpUrl())

    @Test
    fun onlyEncryptionAndThisPhoneNeedNoPermission() {
        assertFalse(asks("https://example.com"))
        assertFalse(asks("http://localhost:8080"))
        assertFalse(asks("http://127.0.0.1:8080"))
        assertFalse(asks("http://[::1]:8080"))
        // A private address, a VPN address and the emulator's host are not encrypted by that.
        for (host in listOf("192.168.1.4", "10.0.2.2", "100.101.102.103", "box.local", "example.com", "127.0.0.1.example.com")) {
            assertTrue(host, asks("http://$host:8080"))
        }
    }

    @Test
    fun aRequestWithoutPermissionIsNotSent() {
        val api = OrchestratorApiClient(OrchestratorEndpoint({ "http://192.0.2.1:8080" }, { "key" }))
        val error = runBlocking { api.testConnection() }.exceptionOrNull()
        assertTrue(error?.cause is UnencryptedConnectionException)
        assertTrue(error!!.message!!.contains("http://192.0.2.1:8080 is not encrypted"))

        val health = runBlocking {
            GatewayHealthChecker().check(BackendSettings(host = "192.0.2.1"), "token")
        }
        assertTrue(health.exceptionOrNull() is UnencryptedConnectionException)
    }

    @Test
    fun aLiveStreamWithoutPermissionIsNotOpened() {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        val request = OrchestratorEndpoint({ "http://192.0.2.1:8080" }, { "key" }).request("x").build()
        Transport.client.newWebSocket(request, object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failure = t
                done.countDown()
            }
        })
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue(failure is UnencryptedConnectionException)
    }

    @Test
    fun permissionCountsForOneOriginOnly() {
        // Resolves nowhere, so a permitted request fails later with another error.
        Transport.unencryptedAllowed = { it == "http://allowed.invalid:8080" }
        fun failure(url: String) = runCatching {
            Transport.client.newCall(Request.Builder().url(url).build()).execute()
        }.exceptionOrNull()
        assertTrue(failure("http://allowed.invalid:8080/a").let { it is IOException && it !is UnencryptedConnectionException })
        assertTrue(failure("http://allowed.invalid:9090/a") is UnencryptedConnectionException)
    }

    @Test
    fun aRedirectIsReportedAndNotFollowed() {
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "http://other.example:8080/x"))
        val api = OrchestratorApiClient(OrchestratorEndpoint({ server.url("/").toString() }, { "key" }))
        val message = runBlocking { api.testConnection() }.exceptionOrNull()?.message
        assertEquals("The server redirects to http://other.example:8080. Enter that address in Settings. (301)", message)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun allClientsUseTheSameAddressAndKey() {
        for (entered in listOf("", "/", "/api/v1", "/api/v1/", "/mobile", "/api/v1/mobile")) {
            val request = OrchestratorEndpoint({ " https://box.example:8443$entered " }, { "key" })
                .request("sessions/3/logs/stream").build()
            assertEquals("https://box.example:8443/api/v1/mobile/sessions/3/logs/stream", request.url.toString())
            assertEquals("key", request.header("X-OpenClaw-API-Key"))
        }
        assertEquals("https://host/base", OrchestratorEndpoint.serverRoot("https://host/base/"))
        assertFalse(OrchestratorEndpoint.isValid("box:8080"))
    }

    @Test
    fun aStoppedEventStreamClosesItsConnection() {
        // Headers arrive, then the server stays silent, as between two events.
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody(": ok\n\n".repeat(20)).throttleBody(7, 1, TimeUnit.SECONDS))
        val events = SseClient(OrchestratorEndpoint({ server.url("/").toString() }, { "key" }))
        var reconnects = 0
        events.onReconnecting = { reconnects++ }
        events.connect("3")
        waitFor { events.isConnected() }
        events.disconnect()
        waitFor { Transport.client.dispatcher.runningCallsCount() == 0 }
        Thread.sleep(200)
        assertEquals(0, reconnects)
        assertEquals(1, server.requestCount)
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("The condition did not become true")
    }

    @Test
    fun bothStreamsSendTheKeyAsAHeader() {
        val endpoint = OrchestratorEndpoint({ server.url("/").toString() }, { "key" })
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(": ok\n\n"))
        val events = SseClient(endpoint)
        events.connect("3")
        val sse = server.takeRequest(5, TimeUnit.SECONDS)!!
        events.disconnect()
        assertEquals("/api/v1/mobile/sessions/3/events/stream", sse.path)
        assertEquals("key", sse.getHeader("X-OpenClaw-API-Key"))

        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        val logs = WebSocketManager(endpoint)
        logs.connect("3")
        var ws = server.takeRequest(5, TimeUnit.SECONDS)!!
        // The event client may already have asked again.
        if (ws.path!!.endsWith("events/stream")) ws = server.takeRequest(5, TimeUnit.SECONDS)!!
        logs.disconnect()
        assertEquals("/api/v1/mobile/sessions/3/logs/stream", ws.path)
        assertEquals("websocket", ws.getHeader("Upgrade"))
        assertEquals("key", ws.getHeader("X-OpenClaw-API-Key"))
        assertNull(ws.requestUrl!!.query)
    }
}
