package dev.remotecontrol.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable data class PreviewInfo(val previewId: String, val port: Int, val url: String, val cookie: String)
@Serializable data class NetSummary(val id: String, val method: String, val url: String, val status: Int, val type: String = "", val size: Long = 0, val ms: Long = 0, val error: String? = null)
@Serializable data class NetRecord(
    val id: String, val method: String, val url: String, val status: Int, val type: String = "",
    val reqHeaders: Map<String, JsonElement> = emptyMap(), val resHeaders: Map<String, JsonElement> = emptyMap(),
    val reqBody: String? = null, val resBody: String? = null, val reqSize: Long = 0, val resSize: Long = 0, val truncated: Boolean = false,
    val start: Long = 0, val ttfb: Long = 0, val end: Long = 0, val error: String? = null,
)
@Serializable data class NetEntryReply(val entry: NetRecord)
