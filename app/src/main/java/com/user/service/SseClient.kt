package com.user.service

import android.util.Log
import com.user.data.OrchestrationEvent
import com.user.data.SseStreamHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * SSE client for GET /api/v1/mobile/sessions/{id}/events/stream.
 *
 * Lifecycle matches WebSocketManager: call connect() in onStart, disconnect() in onStop.
 * Events are emitted to [eventStream]. Use [SseStreamHelper.isLifecycleRelevant] to
 * decide which events warrant a UI refresh.
 *
 * On connection failure the client reconnects with bounded exponential backoff up to
 * [SseStreamHelper.MAX_ATTEMPTS] times, then calls [onMaxAttemptsReached] and stops.
 * Falling back to existing polling behavior is handled by the caller.
 */
class SseClient(private val endpoint: OrchestratorEndpoint) {

    private companion object {
        const val TAG = "SseClient"
    }

    private val client = Transport.client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + Job())

    private val _eventStream = MutableSharedFlow<OrchestrationEvent>(extraBufferCapacity = 64)
    val eventStream: SharedFlow<OrchestrationEvent> = _eventStream

    private val _connected = AtomicBoolean(false)
    private val _attemptCount = AtomicInteger(0)
    @Volatile private var streamJob: Job? = null
    @Volatile private var call: Call? = null

    var onReconnecting: ((attempt: Int) -> Unit)? = null
    var onMaxAttemptsReached: (() -> Unit)? = null

    fun connect(sessionId: String) {
        _attemptCount.set(0)
        doConnect(sessionId)
    }

    private fun doConnect(sessionId: String) {
        streamJob?.cancel()
        streamJob = scope.launch {
            try {
                Log.d(TAG, "Connecting SSE for session $sessionId")

                val request = endpoint.request("sessions/$sessionId/events/stream")
                    .addHeader("Accept", "text/event-stream")
                    .build()

                val seenIds = LinkedHashMap<String, Unit>()

                // Cancelling the job does not end a waiting read; cancelling the call does.
                val newCall = client.newCall(request).also { call = it }
                if (!isActive) return@launch
                newCall.execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.w(TAG, "SSE connect failed: ${response.code}")
                        _connected.set(false)
                        scheduleReconnect(sessionId)
                        return@use
                    }
                    _connected.set(true)
                    _attemptCount.set(0)
                    Log.d(TAG, "SSE connected for session $sessionId")

                    val reader = response.body!!.byteStream().bufferedReader()
                    val frameLines = mutableListOf<String>()
                    reader.forEachLine { line ->
                        when {
                            line.isBlank() -> {
                                if (frameLines.isNotEmpty()) {
                                    val event = SseStreamHelper.parseSseFrame(frameLines)
                                    if (event != null && SseStreamHelper.shouldSendEvent(event, seenIds)) {
                                        _eventStream.tryEmit(event)
                                    }
                                    frameLines.clear()
                                }
                            }
                            line.startsWith(":") -> { /* heartbeat / comment */ }
                            else -> frameLines.add(line)
                        }
                    }

                    _connected.set(false)
                    Log.d(TAG, "SSE stream closed for session $sessionId; scheduling reconnect")
                    scheduleReconnect(sessionId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch
                Log.w(TAG, "SSE error for session: ${e.message}")
                _connected.set(false)
                scheduleReconnect(sessionId)
            }
        }
    }

    private fun scheduleReconnect(sessionId: String) {
        val attempt = _attemptCount.incrementAndGet()
        if (attempt > SseStreamHelper.MAX_ATTEMPTS) {
            Log.w(TAG, "SSE max reconnect attempts reached for session $sessionId")
            onMaxAttemptsReached?.invoke()
            return
        }
        onReconnecting?.invoke(attempt)
        val backoff = SseStreamHelper.backoffMs(attempt)
        Log.d(TAG, "SSE reconnect attempt $attempt in ${backoff}ms")
        streamJob = scope.launch {
            delay(backoff)
            doConnect(sessionId)
        }
    }

    fun disconnect() {
        streamJob?.cancel()
        call?.cancel()
        streamJob = null
        _connected.set(false)
        _attemptCount.set(0)
    }

    fun isConnected(): Boolean = _connected.get()
}
