package dev.remotecontrol.net

import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Route
import dev.remotecontrol.pairing.parsePairing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The app's own connection code against the real relay and the real daemon. Skipped unless `daemon/scripts/relay-live.ts` started them. */
class RelayLiveTest {
    private val file = File(System.getProperty("java.io.tmpdir"), "rc-relay-live-pairing.json").let { f -> System.getenv("RC_RELAY_PAIRING")?.let(::File) ?: f }

    /** One phone for the whole run: its one-time code works once, its key afterwards. */
    private companion object { val device = MemoryDevice("Live test") }

    @Test fun bothWaysThroughTheRealRelay() = runBlocking {
        assumeTrue("relay-live.ts is not running", file.exists())
        val p = parsePairing(file.readText()).getOrThrow()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val c = RcClient(scope, OkHttpClient(), Backoff(base = 50, max = 200, jitter = 0.0), 30_000, device) { true }
            val hello = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.hellos.first() } // listening before it can arrive: it isn't repeated
            c.connect(p) { emptyMap() }
            assertEquals(Route.Relay, (withTimeout(15_000) { c.status.first { it is Conn.Online } } as Conn.Online).via)
            assertEquals(p.relay, withTimeout(5_000) { hello.await() }.value.relay)
            // The daemon repeats an unknown request's name, so this sends and receives a message of several records.
            val long = "é".repeat(400_000)
            assertEquals("unknown request $long", (runCatching { c.request(long) }.exceptionOrNull() as RcException).message)
            val many = (1..50).map { i -> async { (runCatching { c.request("n$i") }.exceptionOrNull() as RcException).message } }.awaitAll()
            assertEquals((1..50).map { "unknown request n$it" }, many)
            c.disconnect()

            val l = withTimeout(15_000) { Links(OkHttpClient(), scope).open(Route.RelayHttps, p) }
            val proof = """"phone":{"key":"${device.publicKey()}","name":"Live test","sig":"${device.sign(l.transcript!!)}"}"""
            assertTrue(l.send("""{"id":1,"type":"hello","token":"${p.token}","protocol":2,$proof}"""))
            assertTrue(l.send("""{"id":2,"type":"$long"}"""))
            val got = mutableListOf<String>() // the session's events come in between
            withTimeout(20_000) { while (got.size < 2) (l.events.receive() as LinkEv.Data).value.let { if ("\"replyTo\"" in it.take(40)) got += it } }
            assertEquals("true", RcJsonOk(got[0]))
            assertTrue(got[1].contains(long))
            l.close()
        } finally { scope.cancel() }
    }

    @Test fun theSealedTunnelWithTheRealDaemon(): Unit = runBlocking {
        assumeTrue("relay-live.ts is not running", file.exists())
        val p = parsePairing(file.readText()).getOrThrow().copy(relay = null)
        assertTrue("the code says the computer seals", p.sealed)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val c = RcClient(scope, OkHttpClient(), Backoff(base = 50, max = 200, jitter = 0.0), 30_000, device) { true }
            val hello = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.hellos.first() } // listening before it can arrive: it isn't repeated
            c.connect(p) { emptyMap() }
            assertEquals(Route.Tunnel, (withTimeout(15_000) { c.status.first { it is Conn.Online } } as Conn.Online).via)
            assertTrue(withTimeout(5_000) { hello.await() }.value.machine.has(dev.remotecontrol.model.Feature.SEALED_TUNNEL))
            val long = "é".repeat(400_000)
            assertEquals("unknown request $long", (runCatching { c.request(long) }.exceptionOrNull() as RcException).message)
            c.disconnect()
            // once a phone has a key, the token alone is not enough: not for an older app, not for a phone that isn't on the list
            c.connect(p.copy(sealed = false, key = null)) { emptyMap() }
            withTimeout(15_000) { c.status.first { it is Conn.Rejected } }
            c.disconnect()
            val stranger = RcClient(scope, OkHttpClient(), Backoff(base = 50, max = 200, jitter = 0.0), 30_000, MemoryDevice()) { true }
            stranger.connect(p.copy(code = null)) { emptyMap() }
            withTimeout(15_000) { stranger.status.first { it is Conn.Rejected } }
            stranger.disconnect()
            c.connect(p.copy(token = "ab".repeat(32))) { emptyMap() }
            withTimeout(15_000) { c.status.first { it is Conn.Rejected } }
            Unit
        } finally { scope.cancel() }
    }
    /** The agent's real browser, over both ways: what it does, a picture, taking over, a tap, and the small pictures of the steps. */
    @Test fun theLiveBrowserOverBothWays(): Unit = runBlocking {
        val id = System.getenv("RC_BROWSER_SESSION")
        assumeTrue("relay-live.ts is not running, or has no Chromium", file.exists() && id != null)
        val p = parsePairing(file.readText()).getOrThrow()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            for (way in listOf(p, p.copy(relay = null))) {
                val c = RcClient(scope, OkHttpClient(), Backoff(base = 50, max = 200, jitter = 0.0), 30_000, device) { true }
                val seen = java.util.Collections.synchronizedList(mutableListOf<dev.remotecontrol.model.Event.Browser>())
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.inbound.collect { t -> ((t.value as? dev.remotecontrol.model.Inbound.EventIn)?.frame?.event as? dev.remotecontrol.model.Event.Browser)?.let { seen += it } } }
                c.connect(way) { emptyMap() }
                assertEquals(if (way.relay == null) Route.Tunnel else Route.Relay, (withTimeout(15_000) { c.status.first { it is Conn.Online } } as Conn.Online).via)
                withTimeout(5_000) { while (seen.none { it.open && it.title == "Book" }) kotlinx.coroutines.delay(20) }
                suspend fun ask(type: String, vararg more: Pair<String, Any>) = c.request(type, kotlinx.serialization.json.buildJsonObject {
                    put("sessionId", kotlinx.serialization.json.JsonPrimitive(id))
                    more.forEach { (k, v) -> put(k, when (v) { is Boolean -> kotlinx.serialization.json.JsonPrimitive(v); is Number -> kotlinx.serialization.json.JsonPrimitive(v); else -> kotlinx.serialization.json.JsonPrimitive(v.toString()) }) }
                })
                val pictures = kotlinx.coroutines.channels.Channel<LinkEv.Blob>(8)
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.pictures.collect { pictures.send(it.value); ask("browserGot") } }
                ask("browserWatch", "on" to true, "ratio" to 0.55)
                val f = withTimeout(8_000) { pictures.receive() }.let { dev.remotecontrol.ui.screens.session.browser.frameOf(it.meta, it.data)!! }
                assertEquals("a JPEG", 0xff to 0xd8, (f.jpeg[0].toInt() and 0xff) to (f.jpeg[1].toInt() and 0xff))
                assertEquals("the page has the phone's shape", 0.55f, f.w / f.h, 0.02f)
                ask("browserControl", "take" to true)
                val field = ask("browserInput", "kind" to "tap", "x" to 0.5, "y" to 0.95)["field"]!!.jsonObject
                assertTrue(field.containsKey("kind"))
                ask("browserControl", "take" to false)
                val steps = dev.remotecontrol.model.RcJson.decodeFromJsonElement(dev.remotecontrol.model.BrowserStepsReply.serializer(), ask("browserSteps")).steps
                assertTrue(steps.toString(), steps.isNotEmpty() && steps.first().pic)
                assertTrue(ask("browserStepPic", "n" to steps.first().n)["pic"]!!.jsonPrimitive.content.length > 500)
                val phones = dev.remotecontrol.model.RcJson.decodeFromJsonElement(dev.remotecontrol.model.PhonesReply.serializer(), ask("phoneList")).phones
                assertEquals(listOf("Live test" to true), phones.map { it.name to it.you })
                ask("browserWatch", "on" to false)
                c.disconnect()
            }
        } finally { scope.cancel() }
    }
    private fun RcJsonOk(s: String) = dev.remotecontrol.model.RcJson.parseToJsonElement(s).jsonObject["ok"]!!.jsonPrimitive.content
}
