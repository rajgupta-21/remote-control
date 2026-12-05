package dev.remotecontrol.pairing

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import kotlinx.serialization.Serializable

const val NOT_RC_CODE = "This code isn't from rc pair"

@Serializable
private data class Payload(val v: Int, val url: String, val token: String, val name: String, val id: String)

private val TOKEN = Regex("^[0-9a-f]{${Constants.TOKEN_HEX_LENGTH}}$")

/** Any wss host (quick tunnel today, a named tunnel later), or plain ws to this phone/emulator's host for development. */
private val URL = Regex("^(wss://[a-z0-9.-]+|ws://(127\\.0\\.0\\.1|10\\.0\\.2\\.2):\\d{1,5})${Constants.WS_PATH}$")

fun parsePairing(text: String): Result<Pairing> = runCatching {
    val p = RcJson.decodeFromString(Payload.serializer(), text.trim())
    require(p.v == Constants.PAIR_VERSION && TOKEN.matches(p.token) && URL.matches(p.url))
    Pairing(p.url, p.token, p.name, p.id)
}.recoverCatching { throw IllegalArgumentException(NOT_RC_CODE) }
