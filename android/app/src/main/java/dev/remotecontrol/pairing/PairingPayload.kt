package dev.remotecontrol.pairing

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import kotlinx.serialization.Serializable

const val NOT_RC_CODE = "This code isn't from rc pair"

@Serializable
private data class Payload(val v: Int, val url: String, val token: String, val name: String, val id: String, val relay: dev.remotecontrol.model.RelayRoute? = null, val sealed: Boolean = false, val key: String? = null, val code: String? = null)

private val TOKEN = Regex("^[0-9a-f]{${Constants.TOKEN_HEX_LENGTH}}$")

/** Any wss host (quick tunnel today, a named tunnel later), or plain ws to this phone/emulator's host for development. */
private val URL = Regex("^(wss://[a-z0-9.-]+|ws://(127\\.0\\.0\\.1|10\\.0\\.2\\.2):\\d{1,5})${Constants.WS_PATH}$")

/** A fingerprint: 128 bits in base64url. */
private val KEY = Regex("^[A-Za-z0-9_-]{22}$")

/** https only: the relay's key travels in a header. Plain http is for development on this phone or emulator. */
private val RELAY_URL = Regex("^(https://[a-z0-9.-]+|http://(127\\.0\\.0\\.1|10\\.0\\.2\\.2):\\d{1,5})$")
fun tunnelOk(url: String) = URL.matches(url)
fun relayOk(r: dev.remotecontrol.model.RelayRoute) = RELAY_URL.matches(r.url) && r.key.length >= 32

fun parsePairing(text: String): Result<Pairing> = runCatching {
    val p = RcJson.decodeFromString(Payload.serializer(), text.trim())
    require(p.v == Constants.PAIR_VERSION && TOKEN.matches(p.token) && (p.relay == null || relayOk(p.relay)))
    require(tunnelOk(p.url) || (p.url.isEmpty() && p.relay != null)) // only the relay was up
    Pairing(p.url, p.token, p.name, p.id, p.relay, p.sealed, p.key?.takeIf { KEY.matches(it) }, p.code)
}.recoverCatching { throw IllegalArgumentException(NOT_RC_CODE) }
