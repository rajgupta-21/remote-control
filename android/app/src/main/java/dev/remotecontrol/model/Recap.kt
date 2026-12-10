package dev.remotecontrol.model

import kotlinx.serialization.Serializable

// "While you were away" (feature `recap`). Mirrors docs/protocol.md "Recap" — change that first.

/**
 * What one session did after `since`: [prompts] sent, [toolCalls] made, [filesChanged] in total, and [last]
 * (the first line of the agent's last reply, ≤ 200 chars). [state] is a [SessionState] name.
 */
@Serializable data class RecapItem(
    val sessionId: String,
    val title: String = "",
    val project: String = "",
    val state: String = "",
    val prompts: Int = 0,
    val toolCalls: Int = 0,
    val filesChanged: Int = 0,
    val needsYou: Boolean = false,
    val last: String? = null,
)

@Serializable data class RecapReply(val items: List<RecapItem> = emptyList())
