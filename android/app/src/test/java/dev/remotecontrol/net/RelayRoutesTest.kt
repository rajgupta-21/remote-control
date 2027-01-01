package dev.remotecontrol.net

import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RelayRoute
import dev.remotecontrol.model.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Which way to the computer is used, and what happens when one of them doesn't work. */
class RelayRoutesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val token = "ab".repeat(32)
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    /** What reached a tunnel in readable form. */
    private val plain = Collections.synchronizedList(mutableListOf<String>())
    private val sockets = Collections.synchronizedList(mutableListOf<WebSocket>())
    private var tunnel: () -> MockResponse = { MockResponse().withWebSocketUpgrade(PlainComputer()) }
    private var relay: () -> MockResponse = { MockResponse().withWebSocketUpgrade(SealedComputer()) }
    private var relayHttps: () -> MockResponse = { MockResponse().setResponseCode(403) }
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                asked += when { path == "/v1" -> "tunnel"; path.endsWith("/ws") -> "relay"; else -> "https" }
                return when { path == "/v1" -> tunnel(); path.endsWith("/ws") -> relay(); else -> relayHttps() }
            }
        }
        start()
    }
    private fun blocked() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
    private fun silent() = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
    private fun computerOffline() = MockResponse().setResponseCode(410).setHeader("x-close", "4404")
    private fun helloReply(text: String) =
        """{"replyTo":${Json.parseToJsonElement(text).jsonObject["id"]!!.jsonPrimitive.content},"ok":true,"machine":{"id":"m","name":"Mac","clis":[]},"sessions":[]}"""

    private inner class PlainComputer : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
        override fun onMessage(webSocket: WebSocket, text: String) { plain += text; webSocket.send(helloReply(text)) }
        // an old daemon takes the greeting for broken JSON
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { webSocket.close(4400, "bad json") }
    }
    private inner class SealedComputer(private val key: String = token) : WebSocketListener() {
        private var seal: RelaySeal? = null
        override fun onOpen(webSocket: WebSocket, response: Response) { sockets += webSocket }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val s = seal ?: return run {
                val hi = RelaySeal.greeting()
                seal = RelaySeal.make(RelaySeal.Role.computer, key, bytes.toByteArray(), hi)
                webSocket.send(hi.toByteString())
            }
            // like the daemon: something sealed with another token ends the link with "unauthorized"
            val m = runCatching { s.open(bytes.toByteArray()) }.getOrElse { webSocket.close(4401, null); return }
            if (m is RelaySeal.Opened.Text) s.text(helloReply(m.text)).forEach { webSocket.send(it.toByteString()) }
        }
    }

    private fun pairing(url: String = "ws://${server.hostName}:${server.port}/v1") =
        Pairing(url, token, "Mac", "m", RelayRoute("http://${server.hostName}:${server.port}", "k".repeat(64)))
    private fun client(goneAfterMs: Long = 0) = RcClient(scope, testHttp(), Backoff(base = 50, max = 200, jitter = 0.0), goneAfterMs) { true }
    private fun RcClient.online() = runBlocking { withTimeout(8_000) { status.first { it is Conn.Online } as Conn.Online } }

    @After fun down() {
        scope.cancel()
        sockets.toList().forEach { runCatching { it.close(1001, "test over") } }
        runCatching { server.shutdown() }
    }

    @Test fun theRelayIsTriedFirstAndTheTunnelIsLeftAlone() {
        val c = client()
        c.connect(pairing()) { emptyMap() }
        assertEquals(Route.Relay, c.online().via)
        assertEquals(listOf("relay"), asked.toList())
    }

    @Test fun aBlockedRelayFallsBackToTheTunnelAtOnce() {
        relay = ::blocked
        val c = client()
        val at = System.nanoTime()
        c.connect(pairing()) { emptyMap() }
        assertEquals(Route.Tunnel, c.online().via)
        assertTrue("did not wait for a timeout", (System.nanoTime() - at) / 1_000_000 < 1_500)
    }

    @Test fun aSilentRelayGetsCompanyAndTheTunnelWins() {
        relay = ::silent
        val c = client()
        c.connect(pairing()) { emptyMap() }
        assertEquals(Route.Tunnel, c.online().via)
    }

    @Test fun theRouteThatWorkedIsTriedFirstNextTime() {
        relay = ::blocked
        val c = client()
        c.connect(pairing()) { emptyMap() }
        c.online()
        asked.clear()
        c.networkChanged()
        runBlocking { withTimeout(5_000) { while (asked.isEmpty() || c.status.value !is Conn.Online) kotlinx.coroutines.delay(20) } }
        assertEquals("tunnel", asked.first())
    }

    @Test fun aPairingWithoutATunnelAddressUsesOnlyTheRelay() {
        val c = client()
        c.connect(pairing(url = "")) { emptyMap() }
        assertEquals(Route.Relay, c.online().via)
    }

    @Test fun aComputerThatIsOfflineIsSaidSoAndNoNewCodeIsAskedFor() = runBlocking {
        relay = ::computerOffline; relayHttps = ::computerOffline
        val c = client()
        c.connect(pairing(url = "wss://no-such-tunnel.invalid/v1")) { emptyMap() }
        val st = withTimeout(8_000) { c.status.first { it is Conn.Unreachable } as Conn.Unreachable }
        assertTrue(st.offline)
        assertFalse(st.addressGone)
    }

    @Test fun onlyWhenNoWayIsLeftANewCodeIsAskedFor() = runBlocking {
        val refused = { MockResponse().setResponseCode(404) }
        relay = refused; relayHttps = refused
        val c = client()
        c.connect(pairing(url = "wss://no-such-tunnel.invalid/v1")) { emptyMap() }
        assertTrue((withTimeout(8_000) { c.status.first { it is Conn.Unreachable } } as Conn.Unreachable).addressGone)
    }

    @Test fun aPhoneThatIsNoLongerPairedIsToldOverTheRelayToo() = runBlocking {
        relay = { MockResponse().withWebSocketUpgrade(SealedComputer(key = "cd".repeat(32))) }
        val c = client()
        c.connect(pairing(url = "")) { emptyMap() }
        withTimeout(8_000) { c.status.first { it is Conn.Rejected } }
        Unit
    }

    private fun tunnelOnly(sealed: Boolean) = Pairing("ws://${server.hostName}:${server.port}/v1", token, "Mac", "m", sealed = sealed)

    @Test fun onTheTunnelTheTokenNeverLeavesThePhoneInReadableForm() {
        tunnel = { MockResponse().withWebSocketUpgrade(SealedComputer()) }
        val c = client()
        c.connect(tunnelOnly(sealed = true)) { emptyMap() }
        assertEquals(Route.Tunnel, c.online().via)
        assertEquals(emptyList<String>(), plain.toList())
    }

    @Test fun anOlderComputerIsStillReachedOverTheTunnel() {
        val c = client()
        c.connect(tunnelOnly(sealed = false)) { emptyMap() }
        assertEquals(Route.Tunnel, c.online().via)
    }

    /** Falling back would let anyone on the way get the token by breaking the sealed attempt. */
    @Test fun aComputerThatSealsIsNeverTriedWithoutTheSeal() = runBlocking {
        val c = client()
        c.connect(tunnelOnly(sealed = true)) { emptyMap() }
        withTimeout(8_000) { c.status.first { it is Conn.Unreachable } }
        withTimeout(8_000) { while (asked.size < 3) kotlinx.coroutines.delay(20) }
        assertEquals(emptyList<String>(), plain.toList())
    }

    @Test fun aWrongTokenOnTheSealedTunnelMeansNotPaired() = runBlocking {
        tunnel = { MockResponse().withWebSocketUpgrade(SealedComputer(key = "cd".repeat(32))) }
        val c = client()
        c.connect(tunnelOnly(sealed = true)) { emptyMap() }
        withTimeout(8_000) { c.status.first { it is Conn.Rejected } }
        Unit
    }
}
