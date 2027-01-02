package com.user.service

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.*
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class AgentInfo(
    val agentId: String,
    val name: String
)

sealed class GatewayEvent {
    object Connecting                                        : GatewayEvent()
    object HandshakeStarted                                  : GatewayEvent()
    data class Ready(val agents: List<AgentInfo>)            : GatewayEvent()
    object Disconnected                                      : GatewayEvent()
    data class StreamDelta(val text: String)                 : GatewayEvent()
    data class StreamFinal(val fullText: String)             : GatewayEvent()
    data class Error(val message: String)                    : GatewayEvent()
    data class AuthError(val message: String)                : GatewayEvent()
    data class PairingRequired(val deviceId: String)         : GatewayEvent()
}

/** How this phone identifies itself to the Gateway. */
interface DeviceIdentity {
    val deviceId: String
    val publicKeyBase64url: String
    fun buildSignature(signedAt: Long, credential: String, nonce: String): String
}

class GatewayClient(
    private val serverUrl: String,
    private val gatewayToken: String,
    private val ed25519: DeviceIdentity,
    private val later: (Long, () -> Unit) -> Unit = { delay, action ->
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(action, delay)
    }
) {
    companion object {
        private val SCOPES = listOf(
            "operator.admin", "operator.approvals", "operator.pairing",
            "operator.read", "operator.write"
        )
    }

    private val client = Transport.client.newBuilder()
        .connectTimeout(GatewayNetworkConfig.CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null

    /** The only connection that counts. What an earlier one or its retry still does is ignored. */
    private var listener: Listener? = null
    private var state = State.DISCONNECTED
        set(value) {
            field = value
            showConnection()
        }

    private val _connection = MutableStateFlow(Connection.DISCONNECTED)
    /** The connection as it is now, not what the last event was. */
    val connection: StateFlow<Connection> = _connection

    /** The chat is open and the Gateway did not refuse this phone. */
    private var shouldReconnect = false
    private var reconnectAttempts = 0

    /** The only retry that counts; an earlier one is ignored when it becomes due. */
    private var pendingRetry: Any? = null

    // Default sessionKey — updated when user picks an agent
    var sessionKey: String = ""
        private set

    // Available agents from snapshot
    var availableAgents: List<AgentInfo> = emptyList()
        private set

    /** Messages of this phone that have no answer yet. */
    private val ownRuns = mutableSetOf<String>()
    private var connectFallbackTimer: android.os.Handler? = null
    private var connectFallbackRunnable: Runnable? = null

    private val _events = MutableSharedFlow<GatewayEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<GatewayEvent> = _events

    enum class Connection { CONNECTED, CONNECTING, RECONNECTING, DISCONNECTED }

    enum class State { DISCONNECTED, CONNECTING, HANDSHAKING, READY }

    // ── Public API ───────────────────────────────────────────

    /** Without a network it only remembers that the chat is open, for [networkAvailable]. */
    @Synchronized
    fun connect(online: Boolean = true) {
        if (state != State.DISCONNECTED) return
        shouldReconnect = true
        if (!online) return
        pendingRetry = null
        state = State.CONNECTING
        _events.tryEmit(GatewayEvent.Connecting)

        val request = Request.Builder().url(serverUrl.trimEnd('/')).build()
        webSocket?.cancel()
        webSocket = client.newWebSocket(request, Listener().also { listener = it })
    }

    /** No network is left, so the connection is dead and trying again is useless. */
    @Synchronized
    fun networkLost() {
        listener = null
        pendingRetry = null
        webSocket?.cancel()
        webSocket = null
        state = State.DISCONNECTED
    }

    /** A network appeared: begin the tries anew, unless connected, closed or refused. */
    @Synchronized
    fun networkAvailable() {
        if (state == State.READY) return
        reconnectAttempts = 0
        // Waits a moment, so that a network that comes and goes causes one try, not many.
        if (state == State.DISCONNECTED) scheduleReconnect()
    }

    /**
     * Switch to a different agent.
     * sessionKey format: agent:<agentId>:main
     */
    fun switchAgent(agentId: String) {
        sessionKey = "agent:$agentId:main"
    }

    @Synchronized
    fun sendMessage(text: String, imageBase64: String? = null, imageMimeType: String = "image/jpeg") {
        if (state != State.READY || sessionKey.isEmpty()) {
            _events.tryEmit(GatewayEvent.Error("Not connected"))
            return
        }

        // Build message string - backend expects a string, not JSON array
        // If imageBase64 is provided, we wrap it in the [image_base64:...] format for the proxy
        val message = if (imageBase64 != null) {
            "${text.ifBlank { "Please analyze this image." }} [image_base64:$imageMimeType:$imageBase64]"
        } else {
            text
        }

        // The Gateway uses it as the id of the run that answers.
        val runId = UUID.randomUUID().toString()
        ownRuns += runId
        val req = JSONObject().apply {
            put("type",   "req")
            put("id",     UUID.randomUUID().toString())
            put("method", "chat.send")
            put("params", JSONObject().apply {
                put("sessionKey",     sessionKey)
                put("message",        message)
                put("deliver",        false)
                put("idempotencyKey", runId)
            })
        }
        webSocket?.send(req.toString())
    }

    @Synchronized
    fun disconnect() {
        listener = null
        pendingRetry = null
        shouldReconnect = false
        reconnectAttempts = 0
        state = State.DISCONNECTED
        connectFallbackRunnable?.let { connectFallbackTimer?.removeCallbacks(it) }
        webSocket?.close(1000, "User closed")
        webSocket = null
        _events.tryEmit(GatewayEvent.Disconnected)
    }

    private fun showConnection(retryComes: Boolean = false) {
        _connection.value = when {
            state == State.READY -> Connection.CONNECTED
            state == State.DISCONNECTED && !retryComes -> Connection.DISCONNECTED
            reconnectAttempts > 0 -> Connection.RECONNECTING
            else -> Connection.CONNECTING
        }
    }

    private fun scheduleReconnect() {
        if (!shouldReconnect || reconnectAttempts >= 5) return
        val delay = minOf(1500L * (reconnectAttempts + 1), 6000L)
        reconnectAttempts++
        showConnection(retryComes = true)
        val retry = Any().also { pendingRetry = it }
        later(delay) {
            synchronized(this) {
                // Otherwise the app was connected again or disconnected meanwhile.
                if (pendingRetry === retry) connect()
            }
        }
    }

    private fun resetReconnect() {
        reconnectAttempts = 0
    }

    fun isReady() = state == State.READY

    fun isActive() = state != State.DISCONNECTED


    // ── WebSocket Listener ───────────────────────────────────

    private inner class Listener : WebSocketListener() {

        /** Runs [action] only for the connection that counts. */
        private fun ifCurrent(action: () -> Unit) = synchronized(this@GatewayClient) {
            if (listener === this) action()
        }

        override fun onOpen(ws: WebSocket, response: Response) = ifCurrent {
            state = State.HANDSHAKING
            _events.tryEmit(GatewayEvent.HandshakeStarted)

            // 2s fallback if no challenge arrives
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val runnable = Runnable {
                ifCurrent {
                    if (state == State.HANDSHAKING) sendConnectFrame(ws, UUID.randomUUID().toString())
                }
            }
            connectFallbackTimer = handler
            connectFallbackRunnable = runnable
            handler.postDelayed(runnable, 600)
        }

        override fun onMessage(ws: WebSocket, text: String) {
            if (text == "pong" || text.isBlank()) return
            ifCurrent {
                try {
                    handleMessage(ws, JSONObject(text))
                } catch (e: Exception) { }
            }
        }

        override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) = ifCurrent {
            if (response?.code == 401 || response?.code == 403) shouldReconnect = false
            state = State.DISCONNECTED
            _events.tryEmit(GatewayEvent.Error(t.message ?: "Connection failed"))
            scheduleReconnect()
        }

        override fun onClosing(ws: WebSocket, code: Int, reason: String) = ifCurrent {
            if (code == 4001) {
                _events.tryEmit(GatewayEvent.AuthError("Token invalid (4001)"))
            }
            // Refused: only the user can change that.
            if (code == 4001 || (code == 1008 && state != State.READY)) shouldReconnect = false
            // Without this answer the connection would look open until a ping fails.
            ws.close(1000, null)
        }

        override fun onClosed(ws: WebSocket, code: Int, reason: String) = ifCurrent {
            state = State.DISCONNECTED
            _events.tryEmit(GatewayEvent.Disconnected)
            scheduleReconnect()
        }
    }

    // ── Message Handler ──────────────────────────────────────

    private fun handleMessage(ws: WebSocket, msg: JSONObject) {
        val type  = msg.optString("type")
        val event = msg.optString("event")
        val msgId = msg.optString("id")

        when {

            // ── connect.challenge ──────────────────────────────
            type == "event" && event == "connect.challenge" -> {
                connectFallbackRunnable?.let { connectFallbackTimer?.removeCallbacks(it) }
                connectFallbackTimer = null
                connectFallbackRunnable = null
                val nonce = msg.optJSONObject("payload")?.optString("nonce") ?: ""
                sendConnectFrame(ws, nonce)
            }

            // ── connect response ───────────────────────────────
            type == "res" && msgId.startsWith("connect-") -> {
                if (!msg.optBoolean("ok", false)) {
                    val errCode = msg.optJSONObject("error")?.optString("code") ?: ""
                    val errMsg  = msg.optJSONObject("error")?.optString("message") ?: "Handshake failed"

                    // Fixed: More specific pairing check to avoid false positives with "repair"
                    val isPairingError = errCode == "UNPAIRED" ||
                            errCode == "NOT_PAIRED" ||
                            errCode == "PAIRING_REQUIRED" ||
                            errMsg.lowercase().contains("pairing required") ||
                            errMsg.lowercase().contains("not paired")

                    if (isPairingError) {
                        _events.tryEmit(GatewayEvent.PairingRequired(ed25519.deviceId))
                    } else {
                        _events.tryEmit(GatewayEvent.Error("Handshake failed: $errMsg"))
                    }
                    shouldReconnect = false
                    state = State.DISCONNECTED
                    return
                }

                // ── Parse agents from snapshot ─────────────────
                val payload  = msg.optJSONObject("payload")
                val snapshot = payload?.optJSONObject("snapshot")
                val defaults = snapshot?.optJSONObject("sessionDefaults")

                val agentsJson = snapshot?.optJSONObject("health")?.optJSONArray("agents")
                val agents = mutableListOf<AgentInfo>()
                if (agentsJson != null) {
                    for (i in 0 until agentsJson.length()) {
                        val a = agentsJson.getJSONObject(i)
                        agents.add(AgentInfo(
                            agentId = a.optString("agentId", "main"),
                            name    = a.optString("name", "Main")
                        ))
                    }
                }

                if (agents.isEmpty()) {
                    agents.add(AgentInfo("main", "Main"))
                }
                availableAgents = agents

                val mainKey = defaults?.optString("mainSessionKey")
                sessionKey = if (!mainKey.isNullOrEmpty()) {
                    mainKey
                } else {
                    val defaultAgentId = defaults?.optString("defaultAgentId") ?: "main"
                    "agent:$defaultAgentId:main"
                }

                state = State.READY
                resetReconnect()
                _events.tryEmit(GatewayEvent.Ready(agents))
            }

            // ── answers ────────────────────────────────────────
            // The Gateway sends "agent" events for the same answer too. They are
            // the raw parts of every run and can be replaced later; "chat" always
            // holds the whole text, and "final" comes once.
            type == "event" && event == "chat" -> {
                val payload = msg.optJSONObject("payload") ?: return
                // Every client receives the events of all conversations.
                val own = payload.optString("runId") in ownRuns
                if (!own && payload.optString("sessionKey") != sessionKey) return

                when (payload.optString("state")) {
                    "delta" -> _events.tryEmit(GatewayEvent.StreamDelta(chatText(payload)))
                    "final", "aborted" -> {
                        ownRuns -= payload.optString("runId")
                        _events.tryEmit(GatewayEvent.StreamFinal(chatText(payload)))
                    }
                    "error" -> {
                        ownRuns -= payload.optString("runId")
                        _events.tryEmit(
                            GatewayEvent.Error(payload.optString("errorMessage").ifBlank { "The answer failed" })
                        )
                    }
                }
            }
        }
    }

    /** The text of a chat event; empty if the run has nothing to show. */
    private fun chatText(payload: JSONObject): String {
        val content = payload.optJSONObject("message")?.optJSONArray("content") ?: return ""
        return (0 until content.length())
            .mapNotNull { content.optJSONObject(it) }
            .filter { it.optString("type") == "text" }
            .joinToString("") { it.optString("text") }
    }

    // ── Connect Frame ────────────────────────────────────────

    private fun sendConnectFrame(ws: WebSocket, nonce: String) {
        val signedAt  = System.currentTimeMillis()
        val signature = ed25519.buildSignature(signedAt, gatewayToken, nonce)

        val frame = JSONObject().apply {
            put("type",   "req")
            put("id",     "connect-${UUID.randomUUID()}")
            put("method", "connect")
            put("params", JSONObject().apply {
                put("minProtocol", 3)
                put("maxProtocol", 3)
                put("client", JSONObject().apply {
                    put("id",       "gateway-client")
                    put("version",  "1.0.0")
                    put("platform", "android")
                    put("mode",     "backend")
                })
                put("role",   "operator")
                put("scopes", org.json.JSONArray(SCOPES))
                put("caps",   org.json.JSONArray())
                put("auth",   JSONObject().apply { put("token", gatewayToken) })
                put("device", JSONObject().apply {
                    put("id",        ed25519.deviceId)
                    put("publicKey", ed25519.publicKeyBase64url)
                    put("signedAt",  signedAt)
                    put("nonce",     nonce)
                    put("signature", signature)
                })
                put("locale",    "en-US")
                put("userAgent", "ClawMobile-Android/1.5.0")
            })
        }
        ws.send(frame.toString())
    }
}
