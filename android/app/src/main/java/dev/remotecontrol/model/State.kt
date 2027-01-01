package dev.remotecontrol.model

/** Everything the UI renders. Built only by [dev.remotecontrol.state.reduce] and the Store. */
data class AppState(
    val conn: Conn = Conn.Unpaired,
    val machine: Machine? = null,
    val sessions: Map<String, SessionUi> = emptyMap(),
    val usage: List<UsageDay> = emptyList(),
    val saved: List<SavedSession> = emptyList(),
)

/** The ways to a computer. The phone uses whichever answers first. */
enum class Route { Tunnel, Relay, RelayHttps }

sealed interface Conn {
    data object Unpaired : Conn
    data object Connecting : Conn
    data class Online(val latencyMs: Int?, val via: Route = Route.Tunnel) : Conn
    /** [offline]: the relay answered, and the computer isn't connected to it (asleep, or without internet). */
    data class Unreachable(val since: Long, val asleepLikely: Boolean, val addressGone: Boolean = false, val offline: Boolean = false) : Conn
    data class Rejected(val message: String) : Conn
}

data class SessionUi(
    val summary: SessionSummary,
    val lastSeq: Long = 0,
    val timeline: List<Item> = emptyList(),
    /** Approvals waiting for an answer, oldest first. */
    val pending: List<PermissionRequest> = emptyList(),
    /** Agent questions waiting for an answer, oldest first. */
    val questions: List<Question> = emptyList(),
    /** Follow-ups waiting for the current turn. */
    val queued: Int = 0,
    /** Context window use from the agent's usage updates. */
    val context: ContextUse? = null,
    /** Session cost so far (agent-reported, USD). */
    val costUsd: Double? = null,
    /** [costUsd] when the current turn started, so its card can show what the turn alone cost. */
    val turnCostStart: Double? = null,
    val changes: List<ChangeFile> = emptyList(),
    val agents: List<AgentNode> = emptyList(),
    val commands: List<SlashCommand> = emptyList(),
    val activeToolId: String? = null,
    val lastError: String? = null,
    /** The agent's browser while it is open. */
    val browser: Event.Browser? = null,
    /** Daemon's lastSeq when we (re)connected; until [lastSeq] reaches it we are replaying history. */
    val syncedSeq: Long = 0,
) {
    val caughtUp: Boolean get() = lastSeq >= syncedSeq
}

sealed interface Item {
    val id: String

    data class UserMsg(override val id: String, val text: String, val attachments: List<AttachmentChip> = emptyList()) : Item

    /** A follow-up waiting on the daemon; replaced by the [UserMsg] when it starts. */
    data class Queued(override val id: String, val text: String, val queueId: String? = null) : Item

    /**
     * Streaming agent text. Chunks are appended to a shared, append-only buffer and each state keeps
     * its own [length], so merging 10k chunks stays linear while old states still read their own text.
     */
    class AgentText(override val id: String, private val buf: StringBuilder, val length: Int, val thought: Boolean = false) : Item {
        val text: String get() = buf.substring(0, length)
        fun append(more: String): AgentText {
            if (buf.length != length) { // someone appended past us (old state reused): fork
                val copy = StringBuilder(buf.substring(0, length)).append(more)
                return AgentText(id, copy, copy.length, thought)
            }
            buf.append(more)
            return AgentText(id, buf, buf.length, thought)
        }
        override fun equals(other: Any?) = other is AgentText && other.id == id && other.length == length && other.buf === buf
        override fun hashCode() = id.hashCode() * 31 + length
        companion object {
            fun of(id: String, text: String, thought: Boolean = false) = StringBuilder(text).let { AgentText(id, it, it.length, thought) }
        }
    }

    /** The browser in the chat; updated in place while it is open. */
    data class Browser(override val id: String, val view: Event.Browser) : Item

    data class Tool(
        override val id: String,
        val kind: String,
        val title: String,
        val status: String,
        val paths: List<String> = emptyList(),
        val added: Int? = null,
        val removed: Int? = null,
        val output: String? = null,
        val subAgent: String? = null,
        /** The shell command of an `execute` tool (ACP `rawInput.command`), when the CLI sends it. */
        val command: String? = null,
    ) : Item

    data class PlanItem(override val id: String, val entries: List<PlanEntry>) : Item
    data class Notice(override val id: String, val text: String, val error: Boolean) : Item

    /** "Remembered N things about this project" at the top of the chat; tap for the list. */
    data class Memory(override val id: String, val items: List<dev.remotecontrol.model.MemoryEntry>) : Item

    /** "Usage limit — resets at 14:30" (local time, formatted when shown). */
    data class Limit(override val id: String, val cli: String, val resetsAt: String) : Item

    /** "Claude reached its limit — continued with Kiro"; tap to open [sessionId]. */
    data class Failover(override val id: String, val from: String, val to: String, val sessionId: String) : Item

    /**
     * End of a turn that used tools: what it did at a glance. [files] were edited (relative paths), [added]/[removed]
     * are lines, [testsPassed] is null when no test command ran, [costUsd] is this turn's cost (null if unknown).
     */
    data class TurnSummary(
        override val id: String,
        val stopReason: String,
        val tools: Int,
        val failedTools: Int,
        val files: List<String>,
        val added: Int,
        val removed: Int,
        val testsPassed: Boolean?,
        val costUsd: Double?,
    ) : Item
}

data class PlanEntry(val content: String, val status: String)

/** Context window use: tokens ([used] of [size], Claude) or only a percent ([pct], Kiro). */
data class ContextUse(val used: Long? = null, val size: Long? = null, val pct: Float? = null) {
    val fraction: Float get() = when {
        used != null && size != null && size > 0 -> (used.toFloat() / size).coerceIn(0f, 1f)
        pct != null -> (pct / 100f).coerceIn(0f, 1f)
        else -> 0f
    }
}

data class AgentNode(
    val id: String,
    val name: String,
    val state: SessionState,
    val activity: String,
    val startedAt: Long,
    val endedAt: Long? = null,
)

data class SlashCommand(val name: String, val description: String)

data class NotifyPrefs(val approval: Boolean = true, val done: Boolean = true, val fail: Boolean = false, val previewErrors: Boolean = false)
