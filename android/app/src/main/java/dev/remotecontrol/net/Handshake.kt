package dev.remotecontrol.net

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement

/** This phone's own key. The private half never leaves the phone ([dev.remotecontrol.data.KeystoreDevice]); tests use one in memory. */
interface DeviceKey {
    /** What the computer's list calls this phone. */
    val name: String
    /** The public key, SPKI in base64. */
    fun publicKey(): String
    /** ECDSA with SHA-256, DER, in base64. */
    fun sign(data: ByteArray): String
}

/**
 * The start of a connection to a computer that has a key of its own (docs/protocol.md, "Keys of each device"; daemon:
 * relaycrypto.ts). The record keys come from the pairing token and two temporary keys that are thrown away afterwards, so a
 * recorded connection can't be read later, also not with the token. The computer signs both greetings with the key whose
 * [fingerprint] was in the pairing code; this phone signs them inside `hello`.
 */
class Handshake(private val token: String, private val fingerprint: String) {
    sealed interface Result {
        /** [transcript]: what this phone signs to prove its key. */
        class Ok(val seal: RelaySeal, val transcript: ByteArray) : Result
        /** Not an answer we understand. */
        data object Unusable : Result
        /** It answered properly, but it is not the computer that was paired. */
        data object OtherComputer : Result
    }

    private val mine = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec(CURVE)); generateKeyPair() }
    val greeting: ByteArray = byteArrayOf(VERSION) + ByteArray(RANDOM).also { SecureRandom().nextBytes(it) } + point(mine.public as ECPublicKey)

    fun finish(answer: ByteArray): Result {
        if (answer.size <= HEAD + POINT || answer[0] != VERSION) return Result.Unusable
        val head = answer.copyOf(HEAD + POINT)
        val own = head.copyOfRange(HEAD, HEAD + POINT)
        return try {
            val signed = Signature.getInstance("SHA256withECDSA").run {
                initVerify(key(own)); update("rc computer v2".toByteArray()); update(greeting); update(head)
                verify(answer.copyOfRange(head.size, answer.size))
            }
            if (fingerprintOf(own) != fingerprint || !signed) return Result.OtherComputer
            val shared = KeyAgreement.getInstance("ECDH").run { init(mine.private); doPhase(key(head.copyOfRange(1 + RANDOM, HEAD)), true); generateSecret() }
            val salt = MessageDigest.getInstance("SHA-256").run { update(greeting); digest(answer) }
            Result.Ok(RelaySeal.withSecret(hex(token) + shared, salt), "rc phone v2".toByteArray() + greeting + answer)
        } catch (_: java.security.GeneralSecurityException) { Result.Unusable } catch (_: IllegalArgumentException) { Result.Unusable }
    }

    companion object {
        private const val VERSION: Byte = 2
        private const val RANDOM = 16
        private const val POINT = 65
        private const val HEAD = 1 + RANDOM + POINT
        private const val CURVE = "secp256r1"
        private val curve: ECParameterSpec by lazy { AlgorithmParameters.getInstance("EC").run { init(ECGenParameterSpec(CURVE)); getParameterSpec(ECParameterSpec::class.java) } }

        /** How a pairing code names the computer's key: 128 bits of its SHA-256. */
        fun fingerprintOf(point: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(point).copyOf(16))

        internal fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private fun BigInteger.bytes32() = toByteArray().let { b -> if (b.size >= 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b }
        internal fun point(k: ECPublicKey): ByteArray = byteArrayOf(4) + k.w.affineX.bytes32() + k.w.affineY.bytes32()
        internal fun key(p: ByteArray): PublicKey {
            require(p.size == POINT && p[0] == 4.toByte())
            val x = BigInteger(1, p.copyOfRange(1, 33)); val y = BigInteger(1, p.copyOfRange(33, 65))
            // Not every provider checks this itself, and a point beside the curve would give away parts of our key.
            val q = (curve.curve.field as java.security.spec.ECFieldFp).p
            require((y * y).mod(q) == (x.modPow(BigInteger.valueOf(3), q) + curve.curve.a * x + curve.curve.b).mod(q)) { "not on the curve" }
            return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), curve))
        }
    }
}
