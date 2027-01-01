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

    private fun withRelay(relayUrl: String, key: String = "k".repeat(64), url: String = "wss://a-b.trycloudflare.com/v1") =
        payload(url = url).dropLast(1) + ""","relay":{"url":"$relayUrl","key":"$key"}}"""

    @Test fun aCodeWithARelayParsesAlsoWithoutATunnel() {
        assertEquals("https://rc-relay.someone.workers.dev", parsePairing(withRelay("https://rc-relay.someone.workers.dev")).getOrThrow().relay!!.url)
        assertEquals("", parsePairing(withRelay("https://rc-relay.someone.workers.dev", url = "")).getOrThrow().url)
        assertTrue("no way in at all", parsePairing(payload(url = "")).isFailure)
        assertTrue("the key would travel in the open", parsePairing(withRelay("http://relay.example.com")).isFailure)
        assertTrue(parsePairing(withRelay("https://relay.example.com", key = "short")).isFailure)
    }

    @Test fun theCodeSaysWhetherTheComputerSealsTheTunnel() {
        val code = """{"v":2,"url":"wss://a.trycloudflare.com/v1","token":"${"ab".repeat(32)}","name":"Mac","id":"m"%s}"""
        assertEquals(true, parsePairing(code.format(""","sealed":true""")).getOrThrow().sealed)
        assertEquals("a code from an older rc", false, parsePairing(code.format("")).getOrThrow().sealed)
    }

    @Test fun theCodeCarriesTheComputersKeyAndAOneTimeCode() {
        val key = "AAAAAAAAAAAAAAAAAAAA_-"
        val p = parsePairing(payload().dropLast(1) + ""","sealed":true,"key":"$key","code":"abc123"}""").getOrThrow()
        assertEquals(key, p.key)
        assertEquals("abc123", p.code)
        // not a fingerprint: treated like a computer without a key, as older ones are
        assertEquals(null, parsePairing(payload().dropLast(1) + ""","key":"no"}""").getOrThrow().key)
        assertEquals(null, parsePairing(payload()).getOrThrow().code)
    }
}
