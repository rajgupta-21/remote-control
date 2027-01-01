package dev.remotecontrol.net

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.HelloOk
import dev.remotecontrol.model.Inbound
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.Route
import dev.remotecontrol.model.decode
import dev.remotecontrol.model.parseFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class RcException(val code: String, message: String, val paths: List<String>? = null, val compareUrl: String? = null) : Exception(message)

/** Something received on connection number [gen]; anything from an older connection is stale and must be dropped. */
data class Tagged<T>(val gen: Long, val value: T)

/**
 * One connection to the daemon, over whichever [Route] answers first. Sends `hello` first, correlates replies by id,
 * reconnects with [Backoff], and stops for good if the daemon says the token is wrong.
 */
class RcClient(
    private val scope: CoroutineScope,
    http: OkHttpClient,
    private val backoff: Backoff = Backoff(),
    private val addressGoneAfterMs: Long = Constants.ADDRESS_GONE_AFTER_MS,
    /** This phone's own key, for computers that ask for it. */
    private val device: DeviceKey? = null,
    /** False when the phone itself has no working internet — then a DNS failure says nothing about the tunnel. */
    private val networkUp: () -> Boolean = { true },
) {
    private val links = Links(http, scope)
    private val _status = MutableStateFlow<Conn>(Conn.Unpaired)
    val status: StateFlow<Conn> = _status
    private val _inbound = MutableSharedFlow<Tagged<Inbound>>(extraBufferCapacity = 4096)
    val inbound: SharedFlow<Tagged<Inbound>> = _inbound
    private val _hellos = MutableSharedFlow<Tagged<HelloOk>>(extraBufferCapacity = 8)
    val hellos: SharedFlow<Tagged<HelloOk>> = _hellos
    private val _pictures = MutableSharedFlow<Tagged<LinkEv.Blob>>(extraBufferCapacity = 2, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    /** Live pictures. Only the newest counts, so old ones are dropped. */
    val pictures: SharedFlow<Tagged<LinkEv.Blob>> = _pictures
    /** Bumped by every connect: identifies the current connection. */
    @Volatile var generation = 0L
        private set

    private val ids = AtomicLong(0)
    private val waiting = ConcurrentHashMap<Long, CompletableDeferred<Inbound.Reply>>()
    @Volatile private var link: Link<String>? = null
    /** The way that worked last is tried first next time. */
    @Volatile private var lastRoute: Route? = null
    private var loop: Job? = null

    @Volatile private var current: Pair<Pairing, () -> Map<String, Long>>? = null

    /** Connect (dropping any previous connection); returns the new connection's generation. */
    @Synchronized
    fun connect(p: Pairing, lastSeq: () -> Map<String, Long>): Long {
        close()
        current = p to lastSeq
        val g = ++generation
        loop = scope.launch { run(lastSeq, g) }
        return g
    }

    /**
     * The phone moved to another network (Wi-Fi ↔ mobile data): the old socket is tied to the old network and may
     * look open for a long time. Drop it and dial again now, with a fresh backoff and "address gone" clock.
     */
    @Synchronized
    fun networkChanged() {
        val (p, seq) = current ?: return
        if (_status.value is Conn.Rejected) return
        backoff.reset()
        connect(p, seq)
    }

    /** New addresses for the same computer: used the next time we connect, the open connection stays. */
    @Synchronized
    fun setRoutes(p: Pairing) { current = current?.let { p to it.second } }

    @Synchronized
    fun close() {
        current = null
        loop?.cancel()
        loop = null
        link?.close()
        link = null
        failAll("offline")
    }

    /** Hang up and stay offline (no computer chosen). */
    @Synchronized
    fun disconnect() {
        close()
        _status.value = Conn.Unpaired
    }

    suspend fun request(type: String, body: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = Constants.REQUEST_TIMEOUT_MS): JsonObject {
        val l = link ?: throw RcException("offline", "Not connected to your computer")
        if (_status.value !is Conn.Online) throw RcException("offline", "Not connected to your computer")
        val id = ids.incrementAndGet()
        val d = CompletableDeferred<Inbound.Reply>()
        waiting[id] = d
        val frame = buildJsonObject {
            put("id", id); put("type", type)
            body.forEach { (k, v) -> put(k, v) }
        }
        if (!l.send(frame.toString())) { waiting.remove(id); throw RcException("offline", "Not connected to your computer") }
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

    private sealed interface Dial {
        class Ok(val route: Route, val link: Link<String>, val hello: Inbound.Reply, val latencyMs: Int) : Dial
        class No(val route: Route, val why: NoWay, val message: String? = null) : Dial
    }

    private fun routes(p: Pairing): List<Route> {
        // The relay first: its address never changes, and only the two ends can read what passes through it.
        val all = listOfNotNull(Route.Relay.takeIf { p.relay != null }, Route.Tunnel.takeIf { p.url.isNotEmpty() })
        // Plain HTTPS works almost everywhere but is slow: always last, also when it was the one that worked.
        return all.sortedByDescending { it == lastRoute } + listOfNotNull(Route.RelayHttps.takeIf { p.relay != null })
    }

    /** Open one route and say hello on it. A cancelled attempt leaves nothing open. */
    private suspend fun attempt(route: Route, p: Pairing, lastSeq: () -> Map<String, Long>): Dial {
        var l: Link<String>? = null
        var won = false
        try {
            l = withTimeoutOrNull(Constants.HELLO_TIMEOUT_MS) { links.open(route, p) } ?: return Dial.No(route, NoWay.Unreachable)
            val id = ids.incrementAndGet()
            val at = System.nanoTime()
            val phone = l.transcript?.let { t -> device?.let { d -> proof(d, t, p.code) } }
            l.send(buildJsonObject {
                put("id", id); put("type", "hello"); put("token", p.token); put("protocol", Constants.PROTOCOL_VERSION)
                phone?.let { put("phone", it) }
                putJsonObject("lastSeq") { lastSeq().forEach { (k, v) -> put(k, v) } }
            }.toString())
            return withTimeoutOrNull(Constants.HELLO_TIMEOUT_MS) {
                var no: Dial? = null
                while (no == null) when (val ev = l.events.receiveCatching().getOrNull()) {
                    is LinkEv.Data -> {
                        val f = runCatching { parseFrame(ev.value) }.getOrNull()
                        if (f is Inbound.Reply && f.replyTo == id) {
                            if (f.ok) { won = true; return@withTimeoutOrNull Dial.Ok(route, l, f, ((System.nanoTime() - at) / 1_000_000).toInt()) }
                            no = Dial.No(route, if (f.error?.code == "unauthorized") NoWay.Rejected else NoWay.Unreachable, f.error?.message)
                        }
                    }
                    is LinkEv.Blob -> Unit // nobody watches yet
                    is LinkEv.Closed -> no = Dial.No(route, if (ev.code == Constants.CLOSE_UNAUTHORIZED) NoWay.Rejected else NoWay.Unreachable)
                    null -> no = Dial.No(route, NoWay.Unreachable)
                }
                no
            } ?: Dial.No(route, NoWay.Unreachable)
        } catch (e: LinkFailed) {
            return Dial.No(route, e.why, if (e.why == NoWay.OtherComputer) OTHER_COMPUTER else null)
        } finally { if (!won) l?.close() }
    }

    /**
     * Try the routes: the next one starts when the one before fails, or stays silent for a moment. The first good hello wins
     * and the others are dropped. The winner goes to [won], so the caller can close it whatever happens next; returns how the
     * other routes failed.
     */
    private suspend fun dial(p: Pairing, lastSeq: () -> Map<String, Long>, won: (Dial.Ok) -> Unit): List<Dial.No> = coroutineScope {
        val left = ArrayDeque(routes(p))
        val results = Channel<Dial>(Channel.UNLIMITED)
        val tries = mutableListOf<Job>()
        val failed = mutableListOf<Dial.No>()
        var running = 0
        fun next() { val r = left.removeFirst(); running++; tries += launch { results.send(attempt(r, p, lastSeq)) } }
        var winner = false
        try {
            while (!winner && (running > 0 || left.isNotEmpty())) {
                if (running == 0) next()
                when (val d = if (left.isEmpty()) results.receive() else withTimeoutOrNull(Constants.NEXT_ROUTE_AFTER_MS) { results.receive() }) {
                    null -> next()
                    is Dial.Ok -> { won(d); winner = true }
                    is Dial.No -> { running--; failed += d; if (d.why == NoWay.Rejected || d.why == NoWay.OtherComputer) break }
                }
            }
        } finally {
            // Also when we are cancelled: a second route that had just answered must not stay open.
            withContext(NonCancellable) {
                tries.forEach { it.cancelAndJoin() }
                while (true) { val d = results.tryReceive().getOrNull() ?: break; if (d is Dial.Ok) d.link.close() }
            }
        }
        failed
    }

    private suspend fun run(lastSeq: () -> Map<String, Long>, gen: Long) {
        var failures = 0
        var goneSince: Long? = null
        while (true) {
            val p = current?.first ?: return
            _status.value = if (failures == 0) Conn.Connecting else _status.value
            var ok: Dial.Ok? = null
            var rejected: String? = null
            val failed: List<Dial.No>
            try {
                failed = dial(p, lastSeq) { ok = it }
                rejected = failed.firstOrNull { it.why == NoWay.Rejected || it.why == NoWay.OtherComputer }?.let { it.message ?: NOT_PAIRED }
                ok?.let { o ->
                    // A superseded loop must not take the place of the new one.
                    if (!synchronized(this) { (gen == generation).also { if (it) link = o.link } }) return
                    rejected = null
                    failures = 0
                    goneSince = null
                    backoff.reset()
                    lastRoute = o.route
                    _status.value = Conn.Online(o.latencyMs, o.route)
                    runCatching { o.hello.decode(HelloOk.serializer()) }.getOrNull()?.let { _hellos.emit(Tagged(gen, it)) }
                    if (pump(o.link, gen) == Constants.CLOSE_UNAUTHORIZED) rejected = NOT_PAIRED
                }
            } finally {
                // A superseded loop may finish after the new one started: only clean up what is still ours.
                synchronized(this) {
                    if (link === ok?.link) link = null
                    if (gen == generation) failAll("offline")
                }
                ok?.link?.close()
            }
            rejected?.let { _status.value = Conn.Rejected(it); return }
            failures++
            val now = System.currentTimeMillis()
            // "Scan again" is only right when no way is left: the tunnel's address is gone and there is no relay, or it refuses our key.
            val offline = failed.any { it.why == NoWay.ComputerOffline }
            val gone = failed.isNotEmpty() && failed.all { it.why == NoWay.AddressGone }
            // networkUp() asks Android; some builds throw during a network switch — treat that as "unknown, assume up".
            val up = gone && runCatching { networkUp() }.getOrDefault(true)
            goneSince = if (up) goneSince ?: now else null
            _status.value = Conn.Unreachable(
                since = (_status.value as? Conn.Unreachable)?.since ?: now,
                asleepLikely = failures >= Constants.ASLEEP_AFTER_FAILURES,
                addressGone = goneSince?.let { now - it >= addressGoneAfterMs } ?: false,
                offline = offline,
            )
            delay(backoff.next())
        }
    }

    /** Hand on everything the computer sends until the link ends; returns its close code. */
    private suspend fun pump(l: Link<String>, gen: Long): Int {
        for (ev in l.events) when (ev) {
            is LinkEv.Closed -> return ev.code
            is LinkEv.Blob -> _pictures.emit(Tagged(gen, ev))
            is LinkEv.Data -> {
                val f = runCatching { parseFrame(ev.value) }.getOrNull() ?: continue
                if (f is Inbound.Reply) waiting.remove(f.replyTo)?.complete(f) else _inbound.emit(Tagged(gen, f))
            }
        }
        return 0
    }

    /** Null when the phone's key store doesn't work: the computer then refuses this phone, and the person is told to pair again. */
    private fun proof(d: DeviceKey, transcript: ByteArray, code: String?) = try {
        buildJsonObject { put("key", d.publicKey()); put("name", d.name); put("sig", d.sign(transcript)); code?.let { put("code", it) } }
    } catch (e: Exception) { runCatching { android.util.Log.w("rc", "this phone's key can't be used", e) }; null }

    private companion object {
        const val NOT_PAIRED = "This phone is not paired with this computer."
        const val OTHER_COMPUTER = "The computer that answered is not the one you paired. If you set rc up again, run rc pair and scan the new code."
    }

    @Suppress("unused") private val json = RcJson
}
