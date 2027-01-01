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

    @Test fun bothWaysThroughTheRealRelay() = runBlocking {
        assumeTrue("relay-live.ts is not running", file.exists())
        val p = parsePairing(file.readText()).getOrThrow()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val c = RcClient(scope, OkHttpClient(), Backoff(base = 50, max = 200, jitter = 0.0), 30_000) { true }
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
            assertTrue(l.send("""{"id":1,"type":"hello","token":"${p.token}","protocol":2}"""))
            assertTrue(l.send("""{"id":2,"type":"$long"}"""))
            val got = withTimeout(20_000) { List(2) { (l.events.receive() as LinkEv.Data).value } }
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
            val c = RcClient(scope, OkHttpClient(), Backoff(base = 50, max = 200, jitter = 0.0), 30_000) { true }
            val hello = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { c.hellos.first() } // listening before it can arrive: it isn't repeated
            c.connect(p) { emptyMap() }
            assertEquals(Route.Tunnel, (withTimeout(15_000) { c.status.first { it is Conn.Online } } as Conn.Online).via)
            assertTrue(withTimeout(5_000) { hello.await() }.value.machine.has(dev.remotecontrol.model.Feature.SEALED_TUNNEL))
            val long = "é".repeat(400_000)
            assertEquals("unknown request $long", (runCatching { c.request(long) }.exceptionOrNull() as RcException).message)
            c.disconnect()
            // an older app: a readable hello still works
            c.connect(p.copy(sealed = false)) { emptyMap() }
            withTimeout(15_000) { c.status.first { it is Conn.Online } }
            c.disconnect()
            c.connect(p.copy(token = "ab".repeat(32))) { emptyMap() }
            withTimeout(15_000) { c.status.first { it is Conn.Rejected } }
            Unit
        } finally { scope.cancel() }
    }
    private fun RcJsonOk(s: String) = dev.remotecontrol.model.RcJson.parseToJsonElement(s).jsonObject["ok"]!!.jsonPrimitive.content
}
