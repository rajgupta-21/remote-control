package dev.remotecontrol.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadTest {
    private val token = "0123456789abcdef".repeat(4)
    private fun payload(v: Int = 2, url: String = "wss://calm-river-1832.trycloudflare.com/v1", tok: String? = token) =
        """{"v":$v,"url":"$url",${tok?.let { "\"token\":\"$it\"," } ?: ""}"name":"MacBook Pro","id":"m1"}"""

    @Test fun validV2PayloadParses() {
        val p = parsePairing(payload()).getOrThrow()
        assertEquals("wss://calm-river-1832.trycloudflare.com/v1", p.url)
        assertEquals(token, p.token)
        assertEquals("MacBook Pro", p.name)
        assertEquals("m1", p.id)
    }

    @Test fun localDevelopmentAddressesAllowed() {
        assertTrue(parsePairing(payload(url = "ws://10.0.2.2:7420/v1")).isSuccess)
        assertTrue(parsePairing(payload(url = "ws://127.0.0.1:7420/v1")).isSuccess)
    }

    @Test fun rejectsEverythingElseWithOneClearMessage() {
        val v1 = """{"v":1,"host":"100.101.7.9","port":7420,"token":"$token","name":"MacBook Pro","id":"m1"}"""
        val bad = listOf(
            v1,
            payload(v = 1),
            payload(tok = null),
            payload(tok = "zz".repeat(32)),
            payload(url = "https://x.trycloudflare.com/v1"),
            payload(url = "wss://x.trycloudflare.com/v2"),
            payload(url = "ws://192.168.1.4:7420/v1"),
            "https://example.com",
            "",
            "{",
        )
        for (b in bad) {
            val r = parsePairing(b)
            assertTrue("accepted: $b", r.isFailure)
            assertEquals("This code isn't from rc pair", r.exceptionOrNull()!!.message)
        }
    }
}
