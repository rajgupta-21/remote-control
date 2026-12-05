package dev.remotecontrol.net

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.HelloOk
import dev.remotecontrol.model.Inbound
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.decode
import dev.remotecontrol.model.parseFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class RcException(val code: String, message: String, val paths: List<String>? = null, val compareUrl: String? = null) : Exception(message)

/**
 * One WebSocket to the daemon. Sends `hello` first, correlates replies by id, reconnects with [Backoff],
 * and stops for good if the daemon says the token is wrong.
 */
class RcClient(
    private val scope: CoroutineScope,
    http: OkHttpClient,
    private val backoff: Backoff = Backoff(),
    private val addressGoneAfterMs: Long = Constants.ADDRESS_GONE_AFTER_MS,
    /** False when the phone itself has no working internet — then a DNS failure says nothing about the tunnel. */
    private val networkUp: () -> Boolean = { true },
) {
    private val http = http.newBuilder().pingInterval(Constants.PING_INTERVAL_MS, TimeUnit.MILLISECONDS).build()
    private val _status = MutableStateFlow<Conn>(Conn.Unpaired)
    val status: StateFlow<Conn> = _status
    private val _inbound = MutableSharedFlow<Inbound>(extraBufferCapacity = 4096)
    val inbound: SharedFlow<Inbound> = _inbound
    private val _hellos = MutableSharedFlow<HelloOk>(extraBufferCapacity = 8)
    val hellos: SharedFlow<HelloOk> = _hellos

    private val ids = AtomicLong(0)
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<Inbound.Reply>>()
    @Volatile private var socket: WebSocket? = null
    private var loop: Job? = null

    fun connect(p: Pairing, lastSeq: () -> Map<String, Long>) {
        close()
        loop = scope.launch { run(p, lastSeq) }
    }

    fun close() {
        loop?.cancel()
        loop = null
        socket?.close(1000, "bye")
        socket = null
        failAll("offline")
    }

    suspend fun request(type: String, body: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = Constants.REQUEST_TIMEOUT_MS): JsonObject {
        val ws = socket ?: throw RcException("offline", "Not connected to your computer")
        if (_status.value !is Conn.Online) throw RcException("offline", "Not connected to your computer")
        val id = ids.incrementAndGet()
        val d = CompletableDeferred<Inbound.Reply>()
        waiting[id] = d
        val frame = buildJsonObject {
            put("id", id); put("type", type)
            body.forEach { (k, v) -> put(k, v) }
        }
        if (!ws.send(frame.toString())) { waiting.remove(id); throw RcException("offline", "Not connected to your computer") }
        val r = try {
            withTimeout(timeoutMs) { d.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw RcException("timeout", "Your computer didn't answer in time")
        } finally {
            waiting.remove(id)
        }
        if (!r.ok) throw RcException(r.error?.code ?: "internal", r.error?.message ?: "Something went wrong", r.error?.paths, r.error?.compareUrl)
        return r.body
    }

    private fun failAll(code: String) {
        waiting.values.forEach { it.completeExceptionally(RcException(code, "Not connected to your computer")) }
        waiting.clear()
    }

    private sealed interface SockEv {
        data class Text(val text: String) : SockEv
        data class Closed(val code: Int, val failed: Boolean, val hostGone: Boolean = false) : SockEv
        data object Opened : SockEv
    }

    private suspend fun run(p: Pairing, lastSeq: () -> Map<String, Long>) {
        var failures = 0
        var goneSince: Long? = null
        while (true) {
            _status.value = if (failures == 0) Conn.Connecting else _status.value
            val events = Channel<SockEv>(Channel.UNLIMITED)
            val req = Request.Builder().url(p.url).build()
            val ws = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { events.trySend(SockEv.Opened) }
                override fun onMessage(webSocket: WebSocket, text: String) { events.trySend(SockEv.Text(text)) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { events.trySend(SockEv.Closed(code, false)) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val gone = t is java.net.UnknownHostException || response?.code == Constants.HTTP_TUNNEL_GONE
                    events.trySend(SockEv.Closed(-1, true, gone))
                }
            })
            socket = ws
            var rejected = false
            var hostGone = false
            var helloSentAt = 0L
            val helloId = ids.incrementAndGet()
            try {
                for (ev in events) {
                    when (ev) {
                        SockEv.Opened -> {
                            helloSentAt = System.nanoTime()
                            val hello = buildJsonObject {
                                put("id", helloId); put("type", "hello"); put("token", p.token); put("protocol", Constants.PROTOCOL_VERSION)
                                putJsonObject("lastSeq") { lastSeq().forEach { (k, v) -> put(k, v) } }
                            }
                            ws.send(hello.toString())
                        }
                        is SockEv.Text -> {
                            val f = runCatching { parseFrame(ev.text) }.getOrNull() ?: continue
                            if (f is Inbound.Reply && f.replyTo == helloId) {
                                if (f.ok) {
                                    failures = 0
                                    backoff.reset()
                                    _status.value = Conn.Online(((System.nanoTime() - helloSentAt) / 1_000_000).toInt())
                                    runCatching { f.decode(HelloOk.serializer()) }.getOrNull()?.let { _hellos.emit(it) }
                                } else if (f.error?.code == "unauthorized") {
                                    rejected = true
                                    _status.value = Conn.Rejected(f.error.message)
                                }
                                continue
                            }
                            if (f is Inbound.Reply) waiting.remove(f.replyTo)?.complete(f)
                            else _inbound.emit(f)
                        }
                        is SockEv.Closed -> {
                            if (ev.code == Constants.CLOSE_UNAUTHORIZED) rejected = true
                            hostGone = ev.hostGone
                            break
                        }
                    }
                }
            } finally {
                socket = null
                ws.cancel()
                failAll("offline")
            }
            if (rejected) {
                if (_status.value !is Conn.Rejected) _status.value = Conn.Rejected("This phone is not paired with this computer.")
                return
            }
            failures++
            val now = System.currentTimeMillis()
            val prev = _status.value as? Conn.Unreachable
            goneSince = if (hostGone && networkUp()) goneSince ?: now else null
            _status.value = Conn.Unreachable(
                since = prev?.since ?: now,
                asleepLikely = failures >= Constants.ASLEEP_AFTER_FAILURES,
                addressGone = goneSince?.let { now - it >= addressGoneAfterMs } ?: false,
            )
            delay(backoff.next())
        }
    }

    @Suppress("unused") private val json = RcJson
}
