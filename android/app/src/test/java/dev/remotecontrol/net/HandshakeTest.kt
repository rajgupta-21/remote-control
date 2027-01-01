package dev.remotecontrol.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyAgreement

/** A computer with its own key, as the daemon's relaycrypto.ts answers. The real one is used in RelayLiveTest. */
class FakeComputer(private val token: String) {
    private val own = pair()
    val fingerprint = Handshake.fingerprintOf(Handshake.point(own.public as ECPublicKey))
    private fun pair() = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    fun answer(phone: ByteArray): Pair<ByteArray, RelaySeal> {
        val temp = pair()
        val head = byteArrayOf(2) + ByteArray(16) { 9 } + Handshake.point(temp.public as ECPublicKey) + Handshake.point(own.public as ECPublicKey)
        val all = head + Signature.getInstance("SHA256withECDSA").run { initSign(own.private); update("rc computer v2".toByteArray()); update(phone); update(head); sign() }
        val shared = KeyAgreement.getInstance("ECDH").run { init(temp.private); doPhase(Handshake.key(phone.copyOfRange(17, 82)), true); generateSecret() }
        return all to RelaySeal.withSecret(Handshake.hex(token) + shared, MessageDigest.getInstance("SHA-256").run { update(phone); digest(all) }, RelaySeal.Role.computer)
    }
}
class MemoryDevice(override val name: String = "Test phone") : DeviceKey {
    val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }!!
    override fun publicKey() = java.util.Base64.getEncoder().encodeToString(pair.public.encoded)!!
    override fun sign(data: ByteArray) = java.util.Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(data); sign() })!!
}

class HandshakeTest {
    private val token = "ab".repeat(32)

    @Test fun bothSidesGetTheSameKeys() {
        val c = FakeComputer(token); val h = Handshake(token, c.fingerprint)
        val (answer, seal) = c.answer(h.greeting)
        val r = h.finish(answer) as Handshake.Result.Ok
        assertEquals(RelaySeal.Opened.Text("hi"), seal.open(r.seal.text("hi")[0]))
        assertEquals(RelaySeal.Opened.Text("yo"), r.seal.open(seal.text("yo")[0]))
    }

    @Test fun anotherComputerIsRefusedAlsoWithTheRightToken() {
        val mine = FakeComputer(token); val other = FakeComputer(token)
        val h = Handshake(token, mine.fingerprint)
        assertEquals(Handshake.Result.OtherComputer, h.finish(other.answer(h.greeting).first))
        // someone in the middle swaps the temporary key and keeps the signature
        val swapped = mine.answer(h.greeting).first.also { a -> other.answer(h.greeting).first.copyInto(a, 17, 17, 82) }
        assertEquals(Handshake.Result.OtherComputer, h.finish(swapped))
        // the answer to an earlier greeting, played again
        assertEquals(Handshake.Result.OtherComputer, Handshake(token, mine.fingerprint).finish(mine.answer(h.greeting).first))
    }

    @Test fun nonsenseIsNotACrash() {
        val c = FakeComputer(token); val h = Handshake(token, c.fingerprint)
        val good = c.answer(h.greeting).first
        for (bad in listOf(ByteArray(0), ByteArray(17) { 1 }, good.copyOf(100), good.copyOf().also { it.fill(7, 83, 147) }, good.copyOf().also { it[0] = 1 }))
            assertTrue(h.finish(bad) !is Handshake.Result.Ok)
    }
}
