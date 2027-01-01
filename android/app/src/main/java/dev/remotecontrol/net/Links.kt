package dev.remotecontrol.net

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RelayRoute
import dev.remotecontrol.model.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Why a route didn't open. */
enum class NoWay {
    /** No answer: the network blocks it, or something on the way is down. */
    Unreachable,
    /** The tunnel's address no longer exists, or the relay doesn't know our key. */
    AddressGone,
    /** The relay answered: the computer isn't connected to it. */
    ComputerOffline,
    /** This phone isn't paired (any more). */
    Rejected,
    /** Something answered in the computer's place, or the computer was set up again. */
    OtherComputer,
}
class LinkFailed(val why: NoWay, cause: Throwable? = null) : Exception(why.name, cause)

sealed interface LinkEv<out T> {
    data class Data<T>(val value: T) : LinkEv<T>
    /** A picture, next to the normal messages. */
    class Blob(val meta: kotlinx.serialization.json.JsonObject, val data: ByteArray) : LinkEv<Nothing>
    data class Closed(val code: Int) : LinkEv<Nothing>
}
/** One open connection. What arrives, and its end, come through [events]. */
interface Link<T> {
    val events: ReceiveChannel<LinkEv<T>>
    /** What this phone signs to prove its key; null when the computer doesn't ask for it. */
    val transcript: ByteArray? get() = null
    /** False when the link is already closed. */
    fun send(data: T): Boolean
    fun close()
}

private const val CLOSE_LOST = 1006

/** Opens the ways to the computer. [scope] keeps an open link running after the opening call has returned. */
class Links(http: OkHttpClient, private val scope: CoroutineScope) {
    private val ws = http.newBuilder().pingInterval(Constants.PING_INTERVAL_MS, TimeUnit.MILLISECONDS).build()
    private val polls = http.newBuilder().callTimeout(Constants.RELAY_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(Constants.RELAY_POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()

    suspend fun open(route: Route, p: Pairing): Link<String> = when (route) {
        Route.Tunnel -> if (p.sealed || p.key != null) sealed(socket(p.url, null, { on -> BytesListener(on) }, { s, b -> s.send(b.toByteString()) }), p)
            else socket(p.url, null, { onText -> TextListener(onText) }, { s, t -> s.send(t) }) // an older rc
        Route.Relay, Route.RelayHttps -> {
            val relay = p.relay ?: throw LinkFailed(NoWay.Unreachable)
            val base = "${relay.url}/r/${RelaySeal.room(p.token)}/phone"
            sealed(if (route == Route.Relay) socket("$base/ws", relay, { on -> BytesListener(on) }, { s, b -> s.send(b.toByteString()) }) else poll(base, relay), p)
        }
    }

    // ---- a WebSocket: the tunnel, and the relay's normal way ----
    private class TextListener(val on: (LinkEv<String>) -> Unit) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) = on(LinkEv.Data(text))
    }
    private class BytesListener(val on: (LinkEv<ByteArray>) -> Unit) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = on(LinkEv.Data(bytes.toByteArray()))
    }

    private suspend fun <T> socket(url: String, relay: RelayRoute?, messages: ((LinkEv<T>) -> Unit) -> WebSocketListener, sendOn: (WebSocket, T) -> Boolean): Link<T> {
        // An address OkHttp refuses is a failed attempt, not a crash.
        val req = try { Request.Builder().url(url).apply { relay?.let { header("Authorization", "Bearer ${it.key}") } }.build() }
            catch (e: IllegalArgumentException) { dev.remotecontrol.data.CrashLog.record(e, "dial a bad address"); throw LinkFailed(NoWay.Unreachable, e) }
        val ch = Channel<LinkEv<T>>(Channel.UNLIMITED)
        fun end(code: Int) { ch.trySend(LinkEv.Closed(code)); ch.close() }
        return suspendCancellableCoroutine { cont ->
            val msgs = messages { ch.trySend(it) }
            val s = ws.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val link = object : Link<T> {
                        override val events get() = ch
                        override fun send(data: T) = sendOn(webSocket, data)
                        override fun close() { webSocket.close(1000, "bye"); webSocket.cancel(); ch.close() }
                    }
                    cont.resume(link) { _, _, _ -> webSocket.cancel() } // cancelled just now: nobody will close it for us
                }
                override fun onMessage(webSocket: WebSocket, text: String) = msgs.onMessage(webSocket, text)
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = msgs.onMessage(webSocket, bytes)
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); end(code) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end(code)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val why = if (relay == null) {
                        if (t is java.net.UnknownHostException || response?.code == Constants.HTTP_TUNNEL_GONE) NoWay.AddressGone else NoWay.Unreachable
                    } else response?.let(::relaySays) ?: NoWay.Unreachable
                    if (cont.isActive) cont.resumeWithException(LinkFailed(why, t))
                    end(CLOSE_LOST)
                }
            })
            cont.invokeOnCancellation { s.cancel() }
        }
    }

    /** What the relay's own HTTP answer means. */
    private fun relaySays(r: Response): NoWay = when {
        r.code == 404 -> NoWay.AddressGone
        r.header("x-close") == Constants.CLOSE_NO_COMPUTER.toString() -> NoWay.ComputerOffline
        else -> NoWay.Unreachable
    }

    // ---- the relay over plain HTTPS, for networks that block WebSockets ----
    private suspend fun poll(base: String, relay: RelayRoute): Link<ByteArray> {
        fun request(path: String, body: RequestBody?) = polls.newCall(Request.Builder().url("$base/$path").header("Authorization", "Bearer ${relay.key}").apply { if (body != null) post(body) }.build())
        val sid = try {
            request("open", ByteArray(0).toRequestBody()).await().use { r ->
                if (!r.isSuccessful) throw LinkFailed(relaySays(r))
                dev.remotecontrol.model.RcJson.parseToJsonElement(r.body!!.string()).jsonObject.getValue("sid").jsonPrimitive.content
            }
        } catch (e: IOException) { throw LinkFailed(NoWay.Unreachable, e) } catch (e: IllegalArgumentException) { throw LinkFailed(NoWay.Unreachable, e) }

        val ch = Channel<LinkEv<ByteArray>>(Channel.UNLIMITED)
        val outbox = Channel<ByteArray>(Channel.UNLIMITED)
        val job = Job(scope.coroutineContext[Job])
        fun end(code: Int) { ch.trySend(LinkEv.Closed(code)); ch.close(); outbox.close(); job.cancel() }
        /** Both ways are numbered, so a request can be repeated after a hiccup without losing or doubling a frame. */
        suspend fun <T> again(call: () -> Call, read: (Response) -> T): T? {
            repeat(4) { i ->
                try { call().await().use { r -> if (r.code < 500) return read(r) } } catch (_: IOException) { /* try again */ }
                delay(250L shl i)
            }
            return null
        }
        val pump = CoroutineScope(scope.coroutineContext + job + Dispatchers.IO)
        pump.launch {
            var n = 0
            for (first in outbox) {
                val batch = mutableListOf(first)
                while (true) batch += outbox.tryReceive().getOrNull() ?: break
                val buf = ByteBuffer.allocate(batch.sumOf { 4 + it.size }).apply { batch.forEach { putInt(it.size); put(it) } }.array()
                n++
                val gone = again({ request("send?sid=$sid&n=$n", buf.toRequestBody()) }) { r -> if (r.isSuccessful) 0 else r.header("x-close")?.toIntOrNull() ?: CLOSE_LOST } ?: CLOSE_LOST
                if (gone != 0) return@launch end(gone)
            }
        }
        pump.launch {
            var ack = 0L
            while (true) {
                val gone = again({ request("recv?sid=$sid&ack=$ack", null) }) { r ->
                    if (r.code != 200) return@again r.header("x-close")?.toIntOrNull() ?: CLOSE_LOST
                    val b = ByteBuffer.wrap(r.body!!.bytes()) // cut off halfway: an IOException, and the same frames are asked for again
                    while (b.remaining() >= 4) ch.trySend(LinkEv.Data(ByteArray(b.getInt()).also { b.get(it) }))
                    ack = r.header("x-last")?.toLongOrNull() ?: ack
                    0
                } ?: CLOSE_LOST
                if (gone != 0) return@launch end(gone)
            }
        }
        return object : Link<ByteArray> {
            override val events get() = ch
            override fun send(data: ByteArray) = outbox.trySend(data).isSuccess
            override fun close() {
                job.cancel(); ch.close(); outbox.close()
                request("close?sid=$sid", ByteArray(0).toRequestBody()).enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: Call, e: IOException) = Unit
                    override fun onResponse(call: Call, response: Response) = response.close()
                })
            }
        }
    }

    // ---- the seal: the relay and the tunnel pass these bytes on and can't read them ----
    private suspend fun sealed(raw: Link<ByteArray>, p: Pairing): Link<String> {
        var kept = false
        try {
            val shake = p.key?.let { Handshake(p.token, it) }
            val hi = shake?.greeting ?: RelaySeal.greeting()
            raw.send(hi)
            val first = withTimeoutOrNull(Constants.HELLO_TIMEOUT_MS) { raw.events.receiveCatching().getOrNull() }
            if (first is LinkEv.Closed && first.code == Constants.CLOSE_UNAUTHORIZED) throw LinkFailed(NoWay.Rejected)
            val answer = (first as? LinkEv.Data)?.value ?: throw LinkFailed(NoWay.Unreachable)
            val made = when (val r = shake?.finish(answer)) {
                null -> SealedLink(raw, RelaySeal.make(RelaySeal.Role.phone, p.token, hi, answer) ?: throw LinkFailed(NoWay.Unreachable), scope, null)
                is Handshake.Result.Ok -> SealedLink(raw, r.seal, scope, r.transcript)
                Handshake.Result.Unusable -> throw LinkFailed(NoWay.Unreachable)
                Handshake.Result.OtherComputer -> throw LinkFailed(NoWay.OtherComputer)
            }
            kept = true
            return made
        } finally { if (!kept) raw.close() }
    }

    private class SealedLink(private val raw: Link<ByteArray>, private val seal: RelaySeal, scope: CoroutineScope, override val transcript: ByteArray?) : Link<String> {
        override val events = Channel<LinkEv<String>>(Channel.UNLIMITED)
        private val job = Job(scope.coroutineContext[Job])
        @Volatile private var heard = System.nanoTime()

        init {
            val s = CoroutineScope(scope.coroutineContext + job)
            s.launch {
                for (ev in raw.events) when (ev) {
                    is LinkEv.Blob -> Unit // only made here, below
                    is LinkEv.Closed -> end(ev.code)
                    is LinkEv.Data -> {
                        heard = System.nanoTime()
                        // A record that doesn't open: something on the way changed it. Start over with new keys.
                        when (val m = runCatching { seal.open(ev.value) }.getOrElse { return@launch end(CLOSE_LOST) }) {
                            is RelaySeal.Opened.Text -> events.trySend(LinkEv.Data(m.text))
                            is RelaySeal.Opened.Blob -> events.trySend(LinkEv.Blob(m.meta, m.data))
                            RelaySeal.Opened.Ping -> sealAndSend { listOf(seal.pong()) }
                            else -> Unit
                        }
                    }
                }
                end(CLOSE_LOST)
            }
            // The relay (or the tunnel) answers WebSocket pings itself, so only this one shows that the computer is still there.
            s.launch {
                while (true) {
                    delay(Constants.PING_INTERVAL_MS)
                    if ((System.nanoTime() - heard) / 1_000_000 > Constants.RELAY_SILENT_MS) return@launch end(CLOSE_LOST)
                    sealAndSend { listOf(seal.ping()) }
                }
            }
        }

        /** Sealing counts the records, so sealing and sending happen in one step. */
        @Synchronized private fun sealAndSend(records: () -> List<ByteArray>): Boolean = records().all { raw.send(it) }
        override fun send(data: String): Boolean = sealAndSend { seal.text(data) }
        private fun end(code: Int) { events.trySend(LinkEv.Closed(code)); close() }
        override fun close() { events.close(); raw.close(); job.cancel() }
    }
}

private suspend fun Call.await(): Response = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { c ->
        c.invokeOnCancellation { cancel() }
        enqueue(object : okhttp3.Callback {
            override fun onFailure(call: Call, e: IOException) { if (c.isActive) c.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) { c.resume(response) { _, r, _ -> r.close() } }
        })
    }
}
