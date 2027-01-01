package dev.remotecontrol.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelaySealTest {
    private val token = "ab".repeat(32)
    private val phoneHi = byteArrayOf(1) + ByteArray(16) { 0x11 }
    private val computerHi = byteArrayOf(1) + ByteArray(16) { 0x22 }
    private fun phone(t: String = token) = RelaySeal.make(RelaySeal.Role.phone, t, phoneHi, computerHi)!!
    private fun computer() = RelaySeal.make(RelaySeal.Role.computer, token, phoneHi, computerHi)!!
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** The daemon checks the same values in relaycrypto.test.ts. If these change, phones and computers stop understanding each other. */
    @Test fun fixedVectorsSharedWithTheComputer() {
        assertEquals("f9db1a8499b25591fc58c0bbd9daaa37", RelaySeal.room(token))
        assertEquals("1dde2671fe94aad3f49f2c5a21156e9aeac600", hex(phone().text("hi")[0]))
        assertEquals("6905b8934c59311cc903be7ebec906342ff0db", hex(computer().text("hi")[0]))
    }

    @Test fun longMessagesArriveWhole() {
        val long = "x→".repeat(RelaySeal.RECORD_MAX / 2)
        val p = phone(); val c = computer()
        val records = c.text(long)
        assertTrue(records.size > 1)
        assertEquals(RelaySeal.Opened.Text(long), records.map { p.open(it) }.last())
        assertEquals(RelaySeal.Opened.Text("next"), p.open(c.text("next")[0]))
    }

    @Test fun aChangedRepeatedSkippedOrForeignRecordDoesNotOpen() {
        val p = phone(); val c = computer()
        val a = p.text("one")[0]; val b = p.text("two")[0]
        assertTrue(runCatching { c.open(a.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }) }.isFailure)
        assertTrue(runCatching { c.open(b) }.isFailure)
        assertEquals(RelaySeal.Opened.Text("one"), c.open(a))
        assertTrue(runCatching { c.open(a) }.isFailure)
        assertTrue(runCatching { computer().open(phone("cd".repeat(32)).text("x")[0]) }.isFailure)
    }

    @Test fun anUnknownGreetingIsRefused() = assertNull(RelaySeal.make(RelaySeal.Role.phone, token, phoneHi, byteArrayOf(2) + ByteArray(16)))
}
