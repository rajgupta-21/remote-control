package dev.remotecontrol.model

import kotlinx.serialization.Serializable

/** What `rc pair` encodes in its QR code (daemon: PairPayload v2), minus the version field. `url` is the WebSocket address. */
@Serializable
data class Pairing(val url: String, val token: String, val name: String, val id: String)
