package dev.remotecontrol.pairing

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import kotlinx.serialization.Serializable

const val NOT_RC_CODE = "This code isn't from rc pair"

@Serializable
private data class Payload(val v: Int, val host: String, val port: Int, val token: String, val name: String, val id: String)

private val TOKEN = Regex("^[0-9a-f]{${Constants.TOKEN_HEX_LENGTH}}$")

/** Tailscale CGNAT range 100.64.0.0/10 (daemon: isTailscale), or localhost for development. */
private fun allowedHost(h: String): Boolean {
    if (h == "127.0.0.1") return true
    val m = Regex("^100\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matchEntire(h) ?: return false
    val parts = m.groupValues.drop(1).map { it.toInt() }
    return parts.all { it in 0..255 } && parts[0] in 64..127
}

fun parsePairing(text: String): Result<Pairing> = runCatching {
    val p = RcJson.decodeFromString(Payload.serializer(), text.trim())
    require(p.v == Constants.PAIR_VERSION && TOKEN.matches(p.token) && allowedHost(p.host) && p.port in 1..65535)
    Pairing(p.host, p.port, p.token, p.name, p.id)
}.recoverCatching { throw IllegalArgumentException(NOT_RC_CODE) }
