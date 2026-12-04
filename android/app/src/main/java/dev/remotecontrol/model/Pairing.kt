package dev.remotecontrol.model

import kotlinx.serialization.Serializable

/** What `rc pair` encodes in its QR code (daemon: PairPayload), minus the version field. */
@Serializable
data class Pairing(val host: String, val port: Int, val token: String, val name: String, val id: String)
