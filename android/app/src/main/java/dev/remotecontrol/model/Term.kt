package dev.remotecontrol.model

import kotlinx.serialization.Serializable

@Serializable data class TermInfo(
    val termId: String, val cwd: String = "", val cmd: String? = null, val title: String = "shell", val sessionId: String? = null,
    val basic: Boolean = false, val running: Boolean = true, val exitCode: Int? = null, val offset: Long = 0, val pid: Int = 0,
)
@Serializable data class TermOpenReply(val terminal: TermInfo)
@Serializable data class TermListReply(val terminals: List<TermInfo> = emptyList())
@Serializable data class TermReplayReply(val offset: Long = 0, val data: String = "", val dropped: Boolean = false)
@Serializable data class Script(val name: String, val cmd: String)
@Serializable data class ScriptsReply(val manager: String = "npm", val scripts: List<Script> = emptyList())
@Serializable data class DevServer(
    val port: Int, val pid: Int? = null, val process: String = "", val cwd: String? = null, val project: String? = null,
    val framework: String? = null, val fromTerminal: Boolean = false, val termId: String? = null,
)
