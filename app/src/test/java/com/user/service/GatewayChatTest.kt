package com.user.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.user.service.GatewayClient.Connection
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The chat against the events that an OpenClaw Gateway (2026.4.10) sends for one answer. */
class GatewayChatTest {
    private val server = MockWebServer()
    private val open = CopyOnWriteArrayList<WebSocket>()
    private val sent = CopyOnWriteArrayList<JSONObject>()
    private val events = CopyOnWriteArrayList<GatewayEvent>()
    private val shown = CopyOnWriteArrayList<Connection>()
    private val retries = CopyOnWriteArrayList<() -> Unit>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val answers get() = events.filterIsInstance<GatewayEvent.StreamFinal>().map { it.fullText }

    private val phone = object : DeviceIdentity {
        override val deviceId = "device"
        override val publicKeyBase64url = "key"
        override fun buildSignature(signedAt: Long, credential: String, nonce: String) = "signature"
    }
    private var refusal: String? = null
    private lateinit var client: GatewayClient

    private inner class Gateway : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            open += webSocket
            webSocket.send("""{"type":"event","event":"connect.challenge","payload":{"nonce":"n"}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val request = JSONObject(text)
            sent += request
            val refused = refusal
            if (refused != null) {
                webSocket.send("""{"type":"res","id":"${request.getString("id")}","ok":false,"error":$refused}""")
                webSocket.close(1008, "refused")
            } else if (request.getString("method") == "connect") webSocket.send(
                """{"type":"res","id":"${request.getString("id")}","ok":true,
                   "payload":{"snapshot":{"sessionDefaults":{"mainSessionKey":"$MAIN"}}}}"""
            )
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            open -= webSocket
            webSocket.close(code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            open -= webSocket
        }
    }

    @Before
    fun start() {
        server.start()
        client = GatewayClient(server.url("/").toString(), "token", phone) { _, retry -> retries += retry }
        scope.launch { client.events.collect { events += it } }
        scope.launch { client.connection.collect { shown += it } }
    }

    @After
    fun stop() {
        client.disconnect()
        scope.cancel()
        server.shutdown()
    }

    private fun accept() = server.enqueue(MockResponse().withWebSocketUpgrade(Gateway()))

    private fun connect() {
        accept()
        client.connect()
        waitFor { client.isReady() }
    }

    private fun waitFor(condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("The condition did not become true: $events")
    }

    private fun event(name: String, payload: JSONObject) {
        val text = JSONObject().put("type", "event").put("event", name).put("payload", payload).toString()
        open.forEach { it.send(text) }
    }

    private fun chat(state: String, text: String?, session: String = MAIN, run: String = "run") = event(
        "chat",
        JSONObject().put("runId", run).put("sessionKey", session).put("state", state).apply {
            if (text != null) put(
                "message",
                JSONObject().put("role", "assistant")
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            )
        }
    )

    /** One answer as the Gateway sends it: raw parts and the text so far, then both ends. */
    private fun answer(vararg parts: String, session: String = MAIN, run: String = "run") {
        fun raw(stream: String, data: JSONObject) = event(
            "agent",
            JSONObject().put("runId", run).put("sessionKey", session).put("stream", stream).put("data", data)
        )
        var text = ""
        for (part in parts) {
            text += part
            raw("assistant", JSONObject().put("text", text).put("delta", part))
            chat("delta", text, session, run)
        }
        raw("lifecycle", JSONObject().put("phase", "end"))
        chat("final", text, session, run)
    }

    /** All events sent before this one have been handled when it arrives. */
    private fun settle() {
        val count = events.size
        chat("delta", "marker", run = "marker")
        waitFor { events.drop(count).any { it == GatewayEvent.StreamDelta("marker") } }
    }

    @Test
    fun oneAnswerIsOneMessageWithItsExactText() {
        connect()
        answer("Hello~", " 🦅", " Got", " you")
        settle()
        assertEquals(listOf("Hello~ 🦅 Got you"), answers)
    }

    @Test
    fun aRetryThatBecomesDueAfterANewConnectionOpensNoSecondOne() {
        server.enqueue(MockResponse().setResponseCode(503))
        client.connect()
        waitFor { retries.size == 1 }
        // The chat is closed and opened again before the retry.
        client.disconnect()
        connect()
        accept()
        retries.forEach { it() }

        answer("Hello~", " Got", " you")
        settle()
        assertEquals(2, server.requestCount)
        assertEquals(listOf("Hello~ Got you"), answers)
    }

    @Test
    fun theRetryStillConnectsAfterAFailure() {
        server.enqueue(MockResponse().setResponseCode(503))
        client.connect()
        waitFor { retries.size == 1 }
        accept()
        retries.single()()
        waitFor { client.isReady() && open.size == 1 }
        answer("Back")
        settle()
        assertEquals(listOf("Back"), answers)
    }

    @Test
    fun aClosedChatTakesNoAnswerAndDoesNotReconnect() {
        connect()
        val old = open.single()
        client.disconnect()
        old.send("""{"type":"event","event":"chat","payload":{"runId":"r","sessionKey":"$MAIN","state":"final",
            "message":{"content":[{"type":"text","text":"late"}]}}}""")
        waitFor { open.isEmpty() }
        assertEquals(emptyList<String>(), answers)
        assertEquals(0, retries.size)
        connect()
        assertEquals(1, open.size)
    }

    @Test
    fun answersOfOtherConversationsAreNotShown() {
        connect()
        answer("foreign", session = "agent:other:cron", run = "other")
        answer("mine")
        settle()
        assertEquals(listOf("mine"), answers)
    }

    @Test
    fun theAnswerToAnOwnMessageIsShownAfterChangingTheAgent() {
        connect()
        client.sendMessage("question")
        waitFor { sent.any { it.getString("method") == "chat.send" } }
        val run = sent.last().getJSONObject("params").getString("idempotencyKey")
        client.switchAgent("other")
        answer("answer", run = run)
        chat("delta", "end", session = "agent:other:main")
        waitFor { GatewayEvent.StreamDelta("end") in events }
        assertEquals(listOf("answer"), answers)
    }

    @Test
    fun replacedTextAndARunWithoutTextAreTakenFromTheFinalEvent() {
        connect()
        chat("delta", "Draft")
        chat("delta", "Better")
        chat("final", "Better answer")
        chat("final", null, run = "silent")
        settle()
        assertEquals(listOf("Better answer", ""), answers)
    }

    @Test
    fun aFailedRunIsReported() {
        connect()
        event("chat", JSONObject().put("runId", "r").put("sessionKey", MAIN).put("state", "error").put("errorMessage", "timeout"))
        settle()
        assertEquals(true, GatewayEvent.Error("timeout") in events)
        assertEquals(emptyList<String>(), answers)
    }

    @Test
    fun theShownConnectionFollowsTheRealOne() {
        connect()
        waitFor { shown.last() == Connection.CONNECTED }
        assertEquals(listOf(Connection.DISCONNECTED, Connection.CONNECTING, Connection.CONNECTED), shown.toList())

        // A failed answer is no lost connection.
        event("chat", JSONObject().put("runId", "r").put("sessionKey", MAIN).put("state", "error"))
        settle()
        assertEquals(Connection.CONNECTED, client.connection.value)

        // The Gateway restarts: never "connected" again before the Gateway accepted the phone.
        shown.clear()
        open.single().close(1012, "service restart")
        waitFor { retries.size == 1 }
        assertEquals(Connection.RECONNECTING, client.connection.value)
        accept()
        retries.single()()
        waitFor { client.connection.value == Connection.CONNECTED }
        assertEquals(Connection.CONNECTED, shown.last())
        assertEquals(1, shown.count { it == Connection.CONNECTED })

        client.disconnect()
        assertEquals(Connection.DISCONNECTED, client.connection.value)
    }

    @Test
    fun aRefusedPhoneIsDisconnectedAndDoesNotTryAgainByItself() {
        refusal = """{"code":"NOT_PAIRED","message":"pairing required"}"""
        accept()
        client.connect()
        waitFor { GatewayEvent.Disconnected in events }
        assertEquals(1, events.count { it is GatewayEvent.PairingRequired })
        assertEquals(Connection.DISCONNECTED, client.connection.value)
        assertEquals(0, retries.size)
        assertEquals(false, Connection.CONNECTED in shown)
    }

    @Test
    fun theLastFailedRetryShowsDisconnected() {
        repeat(6) { server.enqueue(MockResponse().setResponseCode(503)) }
        client.connect()
        repeat(5) { attempt ->
            waitFor { retries.size == attempt + 1 }
            assertEquals(Connection.RECONNECTING, client.connection.value)
            retries[attempt]()
        }
        waitFor { client.connection.value == Connection.DISCONNECTED }
        assertEquals(5, retries.size)
        assertEquals(false, Connection.CONNECTED in shown)
    }

    private fun refusedBy(code: Int, reason: String) = server.enqueue(
        MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.close(code, reason)
            }
        })
    )

    @Test
    fun theChatComesBackWithTheNetworkAfterAllTriesFailed() {
        repeat(6) { server.enqueue(MockResponse().setResponseCode(503)) }
        client.connect()
        repeat(5) { attempt ->
            waitFor { retries.size == attempt + 1 }
            retries[attempt]()
        }
        waitFor { client.connection.value == Connection.DISCONNECTED }

        accept()
        client.networkAvailable()
        assertEquals(Connection.RECONNECTING, client.connection.value)
        retries[retries.size - 1]()
        waitFor { client.connection.value == Connection.CONNECTED }
        answer("Back")
        settle()
        assertEquals(listOf("Back"), answers)
    }

    @Test
    fun aLostNetworkEndsTheConnectionAtOnceWithoutTries() {
        connect()
        client.networkLost()
        assertEquals(Connection.DISCONNECTED, client.connection.value)
        waitFor { open.isEmpty() }
        assertEquals(0, retries.size)
        assertEquals(emptyList<GatewayEvent>(), events.filterIsInstance<GatewayEvent.Error>())
    }

    @Test
    fun repeatedNetworkSignalsOpenOneConnection() {
        connect()
        client.networkLost()
        repeat(5) { client.networkAvailable() }
        // The Gateway would accept every one of them.
        repeat(5) { accept() }
        retries.forEach { it() }
        waitFor { client.isReady() }
        // Later signals and tries change nothing any more.
        client.networkAvailable()
        retries.forEach { it() }
        answer("One")
        settle()
        assertEquals(5, retries.size)
        assertEquals(2, server.requestCount)
        assertEquals(1, open.size)
        assertEquals(listOf("One"), answers)
    }

    @Test
    fun aTryFromBeforeTheLossIsIgnored() {
        server.enqueue(MockResponse().setResponseCode(503))
        client.connect()
        waitFor { retries.size == 1 }
        client.networkLost()
        retries.single()()
        assertEquals(Connection.DISCONNECTED, client.connection.value)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun aMessageIsNotSentAgainAfterTheNetworkReturns() {
        connect()
        client.sendMessage("question")
        waitFor { sent.any { it.getString("method") == "chat.send" } }
        client.networkLost()
        client.sendMessage("while offline")
        client.networkAvailable()
        accept()
        retries.single()()
        waitFor { client.isReady() }
        settle()
        assertEquals(
            listOf("question"),
            sent.filter { it.getString("method") == "chat.send" }.map { it.getJSONObject("params").getString("message") }
        )
    }

    @Test
    fun aClosedChatStaysClosedWhenANetworkAppears() {
        client.networkAvailable()
        connect()
        client.disconnect()
        client.networkAvailable()
        assertEquals(0, retries.size)
        assertEquals(Connection.DISCONNECTED, client.connection.value)
    }

    @Test
    fun aChatOpenedWithoutANetworkConnectsWhenOneAppears() {
        client.connect(online = false)
        assertEquals(0, server.requestCount)
        accept()
        client.networkAvailable()
        retries.single()()
        waitFor { client.isReady() }
    }

    @Test
    fun aRefusedPhoneIsNotTriedAgainWhenANetworkAppears() {
        val refusals = listOf<() -> Unit>(
            { refusal = """{"code":"UNAUTHORIZED","message":"bad token"}"""; accept() },
            { refusal = null; refusedBy(4001, "token") },
            { refusedBy(1008, "unauthorized") },
            { server.enqueue(MockResponse().setResponseCode(401)) },
            { server.enqueue(MockResponse().setResponseCode(403)) },
        )
        refusals.forEachIndexed { index, refuse ->
            refuse()
            val before = events.size
            client.connect() // As the user's Retry does.
            waitFor {
                client.connection.value == Connection.DISCONNECTED && events.drop(before).any {
                    it == GatewayEvent.Disconnected || it is GatewayEvent.Error
                }
            }
            client.networkAvailable()
            assertEquals("refusal $index", 0, retries.size)
            assertEquals(index + 1, server.requestCount)
        }
        // The user's own Retry still works.
        connect()
    }

    private companion object {
        const val MAIN = "agent:main:main"
    }
}
