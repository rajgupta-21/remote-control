package dev.remotecontrol.net

import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Inbound
import dev.remotecontrol.model.Pairing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RcClientTest {
    private lateinit var server: MockWebServer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val token = "a".repeat(64)
    private val daemons = mutableListOf<FakeDaemon>()

    /** A fake daemon socket: records what the phone sent; replies to hello. */
    private inner class FakeDaemon(val helloOk: Boolean = true, val closeAfterHello: Boolean = false) : WebSocketListener() {
        val received = LinkedBlockingQueue<JsonObject>()
        var socket: WebSocket? = null
        init { daemons += this }
        override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) {
            val m = Json.parseToJsonElement(text).jsonObject
            received.add(m)
            val id = m["id"]!!.jsonPrimitive.long
            when (m["type"]!!.jsonPrimitive.content) {
                "hello" -> {
                    if (helloOk) {
                        webSocket.send("""{"replyTo":$id,"ok":true,"machine":{"id":"m","name":"Mac","clis":[]},"sessions":[]}""")
                        if (closeAfterHello) webSocket.close(1001, "bye")
                    } else {
                        webSocket.send("""{"replyTo":$id,"ok":false,"error":{"code":"unauthorized","message":"no"}}""")
                        webSocket.close(4401, "unauthorized")
                    }
                }
                "ping" -> webSocket.send("""{"replyTo":$id,"ok":true,"pong":1}""")
                "boom" -> webSocket.send("""{"replyTo":$id,"ok":false,"error":{"code":"conflict","message":"already"}}""")
            }
        }
    }

    private fun pairing() = Pairing("ws://${server.hostName}:${server.port}/v1", token, "Mac", "m")
    private fun client(addressGoneAfterMs: Long = 30_000, backoffMs: Long = 50, networkUp: () -> Boolean = { true }) =
        RcClient(scope, testHttp(), Backoff(base = backoffMs, max = maxOf(200, backoffMs), jitter = 0.0), addressGoneAfterMs, networkUp = networkUp)

    @Test fun anAddressOkHttpRejectsCountsAsAFailedAttemptNotADeadLoop() = runBlocking {
        val c = client()
        c.connect(Pairing("not a url", token, "Mac", "m")) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Unreachable } }
        assertTrue(st is Conn.Unreachable)
        c.close()
    }

    @Test fun afterDisconnectANetworkChangeDoesNotDialAgain() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(FakeDaemon()))
        val c = client()
        c.connect(pairing()) { emptyMap() }
        withTimeout(5_000) { c.status.first { it is Conn.Online } }
        c.disconnect()
        c.networkChanged()
        Thread.sleep(300)
        assertEquals(1, server.requestCount)
        assertEquals(Conn.Unpaired, c.status.value)
    }

    @Test fun framesCarryTheirConnectionGeneration() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(FakeDaemon()))
        val c = client()
        val g1 = c.generation
        c.connect(pairing()) { emptyMap() }
        val h = withTimeout(5_000) { c.hellos.first() }
        assertEquals(g1 + 1, h.gen)
        assertEquals(c.generation, h.gen)
        c.close()
    }

    @Test fun networkCheckThatThrowsDoesNotStopReconnecting() = runBlocking {
        // Some Android builds throw from getNetworkCapabilities during a network switch.
        val gone = Pairing("wss://no-such-tunnel.invalid/v1", token, "Mac", "m")
        val c = client(networkUp = { throw SecurityException("no") })
        c.connect(gone) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Unreachable } }
        assertTrue(st is Conn.Unreachable)
        c.close()
    }

    @Test fun networkChangedDialsAgainWithoutWaitingForBackoff() = runBlocking {
        val first = FakeDaemon(closeAfterHello = true)
        val second = FakeDaemon()
        server.enqueue(MockResponse().withWebSocketUpgrade(first))
        server.enqueue(MockResponse().withWebSocketUpgrade(second))
        val c = client(backoffMs = 60_000)
        c.connect(pairing()) { emptyMap() }
        first.received.poll(5, TimeUnit.SECONDS)!!
        Thread.sleep(300) // let the first socket close and the loop start its long backoff
        c.networkChanged()
        val hello2 = second.received.poll(3, TimeUnit.SECONDS)
        assertTrue("reconnected within 3 s; now ${c.status.value}, ${server.requestCount} requests reached the server", hello2 != null)
        c.close()
    }

    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() {
        scope.cancel()
        daemons.forEach { d -> runCatching { d.socket?.close(1001, "test over") } }
        runCatching { server.shutdown() }
    }

    @Test fun sendsHelloFirstAndCorrelatesReplies() = runBlocking {
        val d = FakeDaemon()
        server.enqueue(MockResponse().withWebSocketUpgrade(d))
        val c = client()
        c.connect(pairing()) { mapOf("s1" to 5L) }
        withTimeout(5_000) { c.status.first { it is Conn.Online } }
        val hello = d.received.poll(2, TimeUnit.SECONDS)!!
        assertEquals("hello", hello["type"]!!.jsonPrimitive.content)
        assertEquals(token, hello["token"]!!.jsonPrimitive.content)
        assertEquals(5L, hello["lastSeq"]!!.jsonObject["s1"]!!.jsonPrimitive.long)
        val r = c.request("ping")
        assertEquals(1L, r["pong"]!!.jsonPrimitive.long)
        c.close()
    }

    @Test fun errorReplyThrowsRcException() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(FakeDaemon()))
        val c = client()
        c.connect(pairing()) { emptyMap() }
        withTimeout(5_000) { c.status.first { it is Conn.Online } }
        val e = runCatching { c.request("boom") }.exceptionOrNull()
        assertTrue(e is RcException && e.code == "conflict")
        c.close()
    }

    @Test fun reconnectsAndResendsHelloWithFreshLastSeq() = runBlocking {
        val first = FakeDaemon(closeAfterHello = true)
        val second = FakeDaemon()
        server.enqueue(MockResponse().withWebSocketUpgrade(first))
        server.enqueue(MockResponse().withWebSocketUpgrade(second))
        var seq = 1L
        val c = client()
        c.connect(pairing()) { mapOf("s1" to seq++) }
        val hello2 = second.received.poll(5, TimeUnit.SECONDS)!!
        assertEquals("hello", hello2["type"]!!.jsonPrimitive.content)
        assertEquals(2L, hello2["lastSeq"]!!.jsonObject["s1"]!!.jsonPrimitive.long)
        withTimeout(5_000) { c.status.first { it is Conn.Online } }
        c.close()
    }

    @Test fun unauthorizedStopsReconnecting() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(FakeDaemon(helloOk = false)))
        val c = client()
        c.connect(pairing()) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Rejected } }
        assertTrue(st is Conn.Rejected)
        Thread.sleep(400)
        assertEquals(1, server.requestCount)
        c.close()
    }

    @Test fun unreachableAfterRepeatedFailuresLooksAsleep() = runBlocking {
        val dead = Pairing("ws://127.0.0.1:1/v1", token, "Mac", "m")
        val c = client()
        c.connect(dead) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Unreachable && it.asleepLikely } }
        assertTrue((st as Conn.Unreachable).asleepLikely)
        c.close()
    }

    @Test fun hostThatNoLongerResolvesIsReportedAsAddressChanged() = runBlocking {
        val gone = Pairing("wss://no-such-tunnel.invalid/v1", token, "Mac", "m")
        val c = client(addressGoneAfterMs = 0)
        c.connect(gone) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Unreachable && it.addressGone } }
        assertTrue((st as Conn.Unreachable).addressGone)
        c.close()
    }

    @Test fun phoneWithoutInternetNeverClaimsTheAddressChanged() = runBlocking {
        val c = client(addressGoneAfterMs = 0, networkUp = { false })
        c.connect(Pairing("wss://no-such-tunnel.invalid/v1", token, "Mac", "m")) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Unreachable && it.asleepLikely } }
        assertEquals(false, (st as Conn.Unreachable).addressGone)
        c.close()
    }

    @Test fun refusedConnectionIsNotAnAddressChange() = runBlocking {
        val c = client(addressGoneAfterMs = 0)
        c.connect(Pairing("ws://127.0.0.1:1/v1", token, "Mac", "m")) { emptyMap() }
        val st = withTimeout(5_000) { c.status.first { it is Conn.Unreachable && it.asleepLikely } }
        assertEquals(false, (st as Conn.Unreachable).addressGone)
        c.close()
    }

    @Suppress("unused") private fun Inbound.isReply() = this is Inbound.Reply
}
