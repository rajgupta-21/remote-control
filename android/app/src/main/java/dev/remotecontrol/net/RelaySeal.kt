package dev.remotecontrol.net

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The seal between this phone and the computer when they talk through the relay (docs/protocol.md, "Relay"; daemon:
 * relaycrypto.ts, checked against the same test vectors). Keys come from the pairing token and 16 random bytes of each side.
 * Every record is AES-256-GCM with a counter as nonce, so one that is changed, repeated, dropped or reordered does not open.
 */
class RelaySeal private constructor(private val sendKey: SecretKeySpec, private val openKey: SecretKeySpec, private val maxMessage: Int) {
    sealed interface Opened {
        data class Text(val text: String) : Opened
        data object Ping : Opened
        data object Pong : Opened
        /** Bytes (a picture) with a few facts about them. */
        class Blob(val meta: kotlinx.serialization.json.JsonObject, val data: ByteArray) : Opened
        /** One piece of a longer message. */
        data object Part : Opened
        /** A kind from a newer version: genuine, but it means nothing to us. */
        data object Other : Opened
    }

    private var sent = 0L
    private var opened = 0L
    private var parts = ByteArrayOutputStream()

    fun text(s: String): List<ByteArray> {
        val b = s.toByteArray()
        val out = mutableListOf<ByteArray>()
        var at = 0
        while (b.size - at > RECORD_MAX) { out += record(MORE, b, at, RECORD_MAX); at += RECORD_MAX }
        out += record(LAST, b, at, b.size - at)
        return out
    }
    fun ping(): ByteArray = record(PING, ByteArray(0), 0, 0)
    fun pong(): ByteArray = record(PONG, ByteArray(0), 0, 0)

    internal fun record(kind: Byte, b: ByteArray, at: Int, len: Int): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, sendKey, nonce(sent++)) }
        val out = ByteArray(c.getOutputSize(1 + len))
        val n = c.update(byteArrayOf(kind), 0, 1, out, 0)
        c.doFinal(b, at, len, out, n)
        return out
    }

    /** Throws when the record was not made with our key, or is not the next one. */
    fun open(b: ByteArray): Opened {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, openKey, nonce(opened)) }
        val plain = c.doFinal(b)
        opened++
        require(plain.isNotEmpty()) { "empty record" }
        return when (plain[0]) {
            PING -> Opened.Ping
            PONG -> Opened.Pong
            BLOB -> {
                val n = ByteBuffer.wrap(plain, 1, 2).short.toInt() and 0xffff
                Opened.Blob(dev.remotecontrol.model.RcJson.parseToJsonElement(String(plain, 3, n)) as kotlinx.serialization.json.JsonObject, plain.copyOfRange(3 + n, plain.size))
            }
            LAST, MORE -> {
                require(parts.size() + plain.size <= maxMessage) { "message too big" }
                parts.write(plain, 1, plain.size - 1)
                if (plain[0] == MORE) Opened.Part else Opened.Text(parts.toString("UTF-8")).also { parts = ByteArrayOutputStream() }
            }
            else -> Opened.Other
        }
    }

    enum class Role { phone, computer }

    companion object {
        const val RECORD_MAX = 256 * 1024
        private const val VERSION: Byte = 1
        private const val RANDOM_LEN = 16
        private const val LAST: Byte = 0
        private const val MORE: Byte = 1
        private const val PING: Byte = 2
        private const val PONG: Byte = 3
        private const val BLOB: Byte = 4
        private val rng = SecureRandom()

        fun greeting(random: ByteArray = ByteArray(RANDOM_LEN).also { rng.nextBytes(it) }): ByteArray = byteArrayOf(VERSION) + random

        /** The room's name on the relay. It comes from the token, so a new token also means a new room. */
        fun room(token: String): String = derive(token, ByteArray(0), "room", 16).joinToString("") { "%02x".format(it) }

        /** Null when the other side's greeting is not one we know. */
        fun make(role: Role, token: String, phoneGreeting: ByteArray, computerGreeting: ByteArray, maxMessage: Int = 64 * 1024 * 1024): RelaySeal? {
            if (listOf(phoneGreeting, computerGreeting).any { it.size != 1 + RANDOM_LEN || it[0] != VERSION }) return null
            val salt = phoneGreeting.copyOfRange(1, 1 + RANDOM_LEN) + computerGreeting.copyOfRange(1, 1 + RANDOM_LEN)
            val fromPhone = SecretKeySpec(derive(token, salt, "from phone", 32), "AES")
            val fromComputer = SecretKeySpec(derive(token, salt, "from computer", 32), "AES")
            return if (role == Role.phone) RelaySeal(fromPhone, fromComputer, maxMessage) else RelaySeal(fromComputer, fromPhone, maxMessage)
        }

        /** Keys made by [Handshake]: the phone's side. */
        fun withSecret(secret: ByteArray, salt: ByteArray, role: Role = Role.phone): RelaySeal {
            val prk = hmac(salt, secret)
            fun key(from: String) = SecretKeySpec(hmac(prk, "rc relay v2 from $from".toByteArray() + 1.toByte()), "AES")
            return if (role == Role.phone) RelaySeal(key("phone"), key("computer"), 64 * 1024 * 1024) else RelaySeal(key("computer"), key("phone"), 64 * 1024 * 1024)
        }

        private fun nonce(n: Long) = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(n).array())

        /** HKDF-SHA256 (RFC 5869); at most 32 bytes are needed, so one round is enough. */
        private fun derive(token: String, salt: ByteArray, info: String, len: Int): ByteArray {
            val secret = token.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, secret)
            return hmac(prk, "rc relay v1 $info".toByteArray() + 1.toByte()).copyOf(len)
        }
        private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, algorithm)); doFinal(data) }
    }
}
