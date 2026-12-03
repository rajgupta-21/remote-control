package dev.remotecontrol.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadTest {
    private val token = "0123456789abcdef".repeat(4)
    private fun payload(v: Int = 1, host: String = "100.101.7.9", tok: String? = token) =
        """{"v":$v,"host":"$host","port":7420,${tok?.let { "\"token\":\"$it\"," } ?: ""}"name":"MacBook Pro","id":"m1"}"""

    @Test fun validPayloadParses() {
        val p = parsePairing(payload()).getOrThrow()
        assertEquals("100.101.7.9", p.host)
        assertEquals(7420, p.port)
        assertEquals(token, p.token)
        assertEquals("MacBook Pro", p.name)
        assertEquals("m1", p.id)
    }

    @Test fun localhostAllowedForDevelopment() {
        assertTrue(parsePairing(payload(host = "127.0.0.1")).isSuccess)
    }

    @Test fun rejectsEverythingElseWithOneClearMessage() {
        val bad = listOf(
            payload(v = 2),
            payload(tok = null),
            payload(tok = "zz".repeat(32)),
            payload(tok = "ab"),
            payload(host = "8.8.8.8"),
            payload(host = "100.200.1.1"),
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
