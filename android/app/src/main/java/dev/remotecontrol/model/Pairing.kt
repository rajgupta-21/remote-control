package dev.remotecontrol.model

import kotlinx.serialization.Serializable

/** The relay on port 443, for networks that block the tunnel. [key] lets this phone use it; it can't read what passes through. */
@Serializable
data class RelayRoute(val url: String, val key: String)

/**
 * What `rc pair` encodes in its QR code (daemon: PairPayload v2), minus the version field. [url] is the tunnel's WebSocket
 * address; it changes, and the app learns the new one from the computer. Empty when only the relay was up.
 */
@Serializable
data class Pairing(val url: String, val token: String, val name: String, val id: String, val relay: RelayRoute? = null,
    /** The computer understands sealed messages on the tunnel. Once true it stays true: going back would send [token] in readable form. */
    val sealed: Boolean = false)
