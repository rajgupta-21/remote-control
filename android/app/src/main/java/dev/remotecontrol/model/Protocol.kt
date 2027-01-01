@file:Suppress("EnumEntryName")

package dev.remotecontrol.model

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonContentPolymorphicSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// Wire types. Mirrors docs/protocol.md and daemon/src/types/protocol.ts — change those first.

val RcJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

@Serializable
enum class SessionState { starting, working, needs_you, idle, done, error, ended }

@Serializable
enum class AskBefore { everything, risky, nothing }

@Serializable
data class CliInfo(val id: String, val name: String, val installed: Boolean, val version: String? = null, val loggedIn: Boolean? = null)

@Serializable
/** [lidWanted]: the user's choice — keep running with the lid closed (true) or only while it's open. */
/** [reason]: protected · off · idle · refused (then [detail] says why). Null from daemons older than 2026-12-07. */
data class AwakeStatus(
    val holding: Boolean = false, val lidProtected: Boolean = false, val method: String? = null, val lidWanted: Boolean = true,
    val reason: String? = null, val detail: String? = null,
    /** Minutes without a phone (and nothing running) before lid protection pauses; null = always on. */
    val lidTimeoutMin: Int? = null,
)

@Serializable
data class TunnelStatus(val url: String? = null, val healthy: Boolean = false)

@Serializable
data class Machine(
    val id: String,
    val name: String,
    val os: String = "mac",
    val clis: List<CliInfo> = emptyList(),
    val awake: AwakeStatus = AwakeStatus(),
    val tunnel: TunnelStatus = TunnelStatus(),
    val alarm: Boolean = false,
    val devServers: List<DevServer> = emptyList(),
    val stats: MachineStats? = null,
    /** What this daemon supports beyond the base protocol ([Feature]); older daemons send none. */
    val features: List<String> = emptyList(),
    /** Which code the daemon runs; older daemons send none. */
    val version: DaemonVersion? = null,
    /** Earliest next run of an enabled schedule (ISO); absent when paused or none ([Feature.SCHEDULES]). */
    val nextRun: String? = null,
) {
    fun has(f: String) = f in features
}

/** [package] from the daemon's package.json; [commit] = git short sha, absent outside a git checkout. */
@Serializable
data class DaemonVersion(val `package`: String = "", val commit: String? = null)

/** Daemon feature flags (daemon: machine().features). UI for one shows only when the daemon has it. */
object Feature {
    const val SEND_NOW = "sendNow"
    const val LID_TIMEOUT = "lidTimeout"
    const val NEW_SESSION_TITLE = "newSessionTitle"
    const val QUESTIONS = "questions"
    const val UPDATE = "update"
    const val SCHEDULES = "schedules"
    /** Design boards (roadmap Phases 3–6): the Boards list in the Design tab, the board page and "Add to board" in Preview. */
    const val BOARDS = "boards"
    const val BOARD_SHARE = "boardShare"
    const val BOARD_AI = "boardAi"
    /** "While you were away" on Home (`recap` request). */
    const val RECAP = "recap"
    /** Schedule rule `{kind: "webhook"}`: a signed POST to the control tunnel starts the schedule. */
    const val WEBHOOKS = "webhooks"
    /** `designList` / `boardList` with `{all: true}` list every project on the computer (Design → "All projects"). */
    const val GLOBAL_LISTS = "globalLists"
    /** Knowledge graph: the Knowledge tab, "Add to graph" in a session, Settings → Knowledge graph (`knowledge*` requests). */
    const val KNOWLEDGE = "knowledge"
    /** Written notes in the knowledge graph (`notes*` / `note*` requests, `notes` flag on `knowledgeGraph`). */
    const val NOTES = "notes"
    /** `memory` events: the "Remembered N things about this project" line at the top of a chat. */
    const val MEMORY_LINE = "memoryLine"
    /** `SessionSummary.context` and `context_tidied` events: the context ring in the session's top bar. */
    const val CONTEXT_METER = "contextMeter"
    /** `failover` / `limit` events: a usage limit moves the task to the other CLI, or waits for the reset. */
    const val FAILOVER = "failover"
    /** Code map: repo nodes and repo→repo edges in the Knowledge graph (`repos` flag on `knowledgeGraph`). */
    const val CODE_MAP = "codeMap"
    /** Docker containers and compose projects: Home's Containers section and the Containers page (`container*` requests). */
    const val CONTAINERS = "containers"
    /** Rules both CLIs follow (CLAUDE.md, mirrored to kiro's steering) and Claude's memories: Library → Rules (`rules*`, `memory*` requests). */
    const val RULES = "rules"
    /** Every phone has its own key: the computer's list of phones (`phoneList`, `phoneRemove`). */
    const val PHONES = "phones"
    /** `browser` events: an agent's browser that this phone can watch live and take over (`browser*` requests). */
    const val BROWSER = "browser"
    /** The tunnel can carry sealed messages, like the relay: its provider can't read them and never sees the token. */
    const val SEALED_TUNNEL = "sealedTunnel"
}

/** Topics of the machine-level `notice` event; each one becomes a phone notification. */
object NoticeTopic {
    const val SCHEDULE_RUN = "schedule_run"
    const val BOARD_COMMENT = "board_comment"
    const val UPDATE_AVAILABLE = "update_available"
    /** The agent asks for the person in its browser; `ref` is the session. */
    const val BROWSER = "browser"
}

/** Computer health for the dashboard: CPU % and memory % (0–100), battery % if it has one, uptime in seconds. */
@Serializable
data class MachineStats(val cpu: Int = 0, val mem: Int = 0, val battery: Int? = null, val charging: Boolean? = null, val uptimeS: Long = 0)

@Serializable
data class PermOption(val optionId: String, val name: String, val kind: String)

@Serializable
data class PermissionRequest(
    val requestId: String,
    val toolCallId: String,
    val title: String,
    val kind: String,
    val detail: String? = null,
    val options: List<PermOption> = emptyList(),
)

@Serializable
data class SessionSummary(
    val id: String,
    val title: String,
    val cwd: String,
    val project: String,
    val branch: String? = null,
    val cli: String,
    val model: String? = null,
    val agent: String? = null,
    val askBefore: AskBefore = AskBefore.risky,
    val state: SessionState,
    val createdAt: String,
    val updatedAt: String,
    val lastSeq: Long = 0,
    val added: Int = 0,
    val removed: Int = 0,
    val filesChanged: Int = 0,
    val queued: Int = 0,
    val pending: List<PermissionRequest>? = null,
    val pendingPermission: PermissionRequest? = null,
    val worktree: WorktreeInfo? = null,
    /** Questions waiting for an answer (so a reconnecting phone shows them). */
    val questions: List<Question> = emptyList(),
    /** Set when a schedule started this session ([Feature.SCHEDULES]). */
    val schedule: ScheduleTag? = null,
    /** Context fill as the CLI last reported it ([Feature.CONTEXT_METER]); Kiro reports a percent only. */
    val context: SummaryContext? = null,
    /** Set while the session waits for a usage limit to reset ([Feature.FAILOVER]). */
    val limit: LimitWait? = null,
) {
    /** Every approval waiting, oldest first (falls back to the single field older daemons send). */
    val allPending: List<PermissionRequest> get() = pending ?: listOfNotNull(pendingPermission)
}

@Serializable data class SummaryContext(val pct: Int = 0, val used: Long? = null, val size: Long? = null)
@Serializable data class LimitWait(val cli: String = "", val resetsAt: String = "")
/** One thing a new session was told about its project; [from]: note · decision · claude · kiro. */
@Serializable data class MemoryEntry(val title: String = "", val from: String = "note")

/** What a user bubble shows for an attachment (never the image data). */
@Serializable
data class AttachmentChip(val kind: String, val name: String? = null, val path: String? = null)

@Serializable
data class ChangeFile(
    val path: String,
    val status: String,
    val added: Int = 0,
    val removed: Int = 0,
    val fromSession: Boolean = false,
    val hadPriorChanges: Boolean = false,
)

@Serializable
data class SavedSession(val id: String, val cwd: String, val title: String, val updatedAt: String = "")

@Serializable
data class UsageDay(
    val date: String,
    val credits: Double? = null,
    val costUsd: Double? = null,
    val tokens: Long? = null,
    val prompts: Int = 0,
    val toolCalls: Int = 0,
    val filesChanged: Int = 0,
    val activeMinutes: Int = 0,
)

@Serializable data class FileEntry(val name: String, val path: String, val dir: Boolean, val size: Long? = null)
@Serializable data class DirEntry(val name: String, val path: String)
/** One row of the combined sessions list: live/ended (sessionId) or a tool's saved session (savedId, state "saved"). */
@Serializable data class SessionRow(
    val sessionId: String? = null, val savedId: String? = null, val cli: String = "", val title: String = "", val cwd: String = "",
    val project: String = "", val branch: String? = null, val state: String = "saved", val updatedAt: String = "", val needsYou: Boolean = false,
)
@Serializable data class AllSessionsReply(val sessions: List<SessionRow> = emptyList(), val next: String? = null, val total: Int = 0)

/** A design on the computer: versions made, versions whose index.html exists (ready), and the session building it. */
@Serializable data class ArtifactInfo(
    val id: String, val title: String = "", val kind: String = "screen", val createdAt: String = "", val updatedAt: String = "",
    val versions: List<Int> = emptyList(), val ready: List<Int> = emptyList(), val agent: String? = null, val sessionId: String? = null,
    /** The project folder, set when listed with `{all: true}`. */
    val cwd: String? = null,
)
@Serializable data class ArtifactsReply(val artifacts: List<ArtifactInfo> = emptyList())
@Serializable data class DesignStartReply(val artifactId: String, val version: Int, val sessionId: String)
@Serializable data class VersionFilesReply(val files: Map<String, String> = emptyMap(), val sizeBytes: Long = 0)
@Serializable data class ShareReply(val shareId: String, val url: String, val expiresAt: String)

@Serializable data class WorktreeInfo(val path: String, val cwd: String, val branch: String, val base: String, val repo: String)

/** A worktree the computer remembers (kept, or its session is gone); [sessionId] when a live session runs in it. */
@Serializable data class KeptWorktree(val path: String, val cwd: String, val branch: String, val base: String, val repo: String, val title: String = "", val sessionId: String? = null) {
    val info get() = WorktreeInfo(path, cwd, branch, base, repo)
}
@Serializable data class WorktreesReply(val worktrees: List<KeptWorktree> = emptyList())

@Serializable data class Project(val path: String, val name: String)

// ---- replies ----

@Serializable data class HelloOk(val machine: Machine, val sessions: List<SessionSummary> = emptyList(), val terminals: List<TermInfo> = emptyList(), val relay: RelayRoute? = null)
@Serializable data class SessionReply(val session: SessionSummary)
@Serializable data class SessionsReply(val sessions: List<SessionSummary> = emptyList())
@Serializable data class SavedReply(val saved: List<SavedSession> = emptyList())
@Serializable data class ChangesReply(val files: List<ChangeFile> = emptyList(), val otherSessionInRepo: Boolean = false)
@Serializable data class DiffReply(val diff: String = "", val truncated: Boolean = false)
@Serializable data class FilesReply(val entries: List<FileEntry> = emptyList())
@Serializable data class ReadReply(val text: String = "", val truncated: Boolean = false, val binary: Boolean = false)
@Serializable data class SearchHit(val path: String)
@Serializable data class SearchReply(val files: List<SearchHit> = emptyList())
@Serializable data class GrepMatch(val path: String, val line: Int, val text: String)
@Serializable data class GrepReply(val matches: List<GrepMatch> = emptyList(), val truncated: Boolean = false)
/** One blamed line; [time] is unix seconds. Uncommitted lines have author "Not committed yet". */
@Serializable data class BlameLine(val line: Int, val sha: String, val author: String, val time: Long, val summary: String = "")
@Serializable data class BlameReply(val lines: List<BlameLine> = emptyList())
@Serializable data class FileCommit(val sha: String, val author: String, val time: Long, val subject: String)
@Serializable data class FileLogReply(val commits: List<FileCommit> = emptyList())
@Serializable data class DirsReply(val dirs: List<DirEntry> = emptyList())
@Serializable data class ProjectsReply(val projects: List<Project> = emptyList())
@Serializable data class UsageReply(val days: List<UsageDay> = emptyList())
@Serializable data class CommitReply(val commit: String)
@Serializable data class AgentInfoReply(val info: JsonObject? = null)

/** What `updateCheck` reports about the rc checkout on the computer (newest commit first, at most 50). */
@Serializable data class UpdateCommit(val sha: String = "", val subject: String = "")
@Serializable data class UpdateInfo(
    val current: String = "", val latest: String? = null, val branch: String? = null,
    val behind: Int = 0, val ahead: Int = 0, val commits: List<UpdateCommit> = emptyList(),
    val dirty: Boolean = false, val busy: Boolean = false,
    /** False when rc was started by hand: after updating, the owner restarts it. */
    val restartable: Boolean = true,
)
/** `updateApply` accepted: short shas before and after. Progress follows as [Event.UpdateProgress]. */
@Serializable data class UpdateStarted(val from: String = "", val to: String = "")

@Serializable
data class RcError(val code: String, val message: String = "", val paths: List<String>? = null, val compareUrl: String? = null)

// ---- events ----

@Serializable(with = EventSerializer::class)
sealed interface Event {
    @Serializable data class State(val state: SessionState, val summary: SessionSummary) : Event
    @Serializable data class User(val text: String, val attachments: List<AttachmentChip> = emptyList()) : Event
    /** [queueId] lets the phone ask for "send now" (daemons with [Feature.SEND_NOW]). */
    @Serializable data class Queued(val text: String, val position: Int = 1, val queueId: String? = null) : Event
    @Serializable data class QueueCleared(val count: Int = 0) : Event
    @Serializable data class Acp(val update: JsonObject) : Event
    @Serializable data class Permission(val request: PermissionRequest) : Event
    /** [reason]: why rc answered for the user (e.g. a blocked write); the chat shows it as a small line. */
    @Serializable data class PermissionResolved(val requestId: String, val optionId: String? = null, val by: String, val reason: String? = null) : Event
    @Serializable data class TurnEnd(val stopReason: String = "end_turn") : Event
    @Serializable data class Changes(val files: List<ChangeFile> = emptyList()) : Event
    @Serializable data class Error(val message: String) : Event
    @Serializable data class MachineEv(val machine: Machine) : Event
    @Serializable data class Term(val termId: String, val offset: Long, val data: String) : Event
    @Serializable data class TermExit(val termId: String, val code: Int = 0) : Event
    @Serializable data class PreviewNet(val previewId: String, val entry: NetSummary) : Event
    /** The agent asks the user something with choices (ACP form elicitation; daemons with [Feature.QUESTIONS]). */
    @Serializable data class Question(val question: dev.remotecontrol.model.Question) : Event
    @Serializable data class QuestionResolved(val requestId: String) : Event
    /** Something to show as a notification ([NoticeTopic]); machine-level, never replayed. */
    @Serializable data class Notice(val topic: String, val title: String = "", val text: String = "", val ref: String? = null) : Event
    /** One step of an update of rc itself ([Feature.UPDATE]); machine-level, never replayed. [step]: see [UpdateStep]. */
    @Serializable data class UpdateProgress(val step: String = "", val ok: Boolean? = null, val message: String? = null, val to: String? = null) : Event
    /** A scheduled run changed ([Feature.SCHEDULES]); machine-level. [run] is the whole run. */
    @Serializable data class ScheduleRunEv(val scheduleId: String = "", val runId: String = "", val state: String = "", val run: ScheduleRun? = null) : Event
    /**
     * A machine-level board event ([BOARD_EVENT_KINDS], features `boards`/`boardShare`/`boardAi`). Kept as the raw JSON
     * object because the app only forwards it to the board page (and refreshes the Boards list).
     */
    @Serializable(with = BoardEventSerializer::class) data class BoardEv(val kind: String, val raw: JsonObject) : Event
    /** What a new session was told about its project ([Feature.MEMORY_LINE]). */
    @Serializable data class Memory(val count: Int = 0, val items: List<MemoryEntry> = emptyList()) : Event
    /** The context was compacted: by rc ([by] "rc") or by the CLI itself ([Feature.CONTEXT_METER]). */
    @Serializable data class ContextTidied(val by: String? = null) : Event
    /** Out of usage and no other CLI to take over: the prompt is sent again after [resetsAt] ([Feature.FAILOVER]). */
    @Serializable data class Limit(val cli: String = "", val resetsAt: String = "", val estimated: Boolean = false) : Event
    /** Out of usage: the task continues in [sessionId] with the [to] CLI ([Feature.FAILOVER]). */
    @Serializable data class Failover(val from: String = "", val to: String = "", val sessionId: String = "", val resetsAt: String? = null) : Event
    /** A container job started, made progress or ended ([Feature.CONTAINERS]); to every phone. */
    @Serializable data class ContainerJobEv(val job: ContainerJob) : Event
    /** New lines of a log stream this phone opened ([Feature.CONTAINERS]). */
    @Serializable data class ContainerLogs(val streamId: String, val lines: List<LogLine> = emptyList()) : Event
    /** A log stream is over. [reason]: stopped · exited · idle · error. */
    @Serializable data class ContainerLogsEnd(val streamId: String, val reason: String = "stopped", val message: String? = null) : Event
    /** The agent's browser, whole with every change ([Feature.BROWSER]). [control]: agent or you. [ask]: why the agent wants the person. [why]: why it closed unplanned. */
    @Serializable data class Browser(val open: Boolean = false, val control: String = "agent", val site: String = "", val title: String = "", val step: BrowserStep? = null,
        val ask: String? = null, val dialog: BrowserDialog? = null, val why: String? = null) : Event
    @Serializable data class Unknown(val kind: String = "") : Event
}

/** Event kinds decoded as [Event.BoardEv]. */
val BOARD_EVENT_KINDS = setOf("board_changed", "board_ai", "board_visitor", "board_comment", "board_approval", "board_suggestion")

object BoardEventSerializer : KSerializer<Event.BoardEv> {
    override val descriptor = JsonObject.serializer().descriptor
    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Event.BoardEv {
        val o = (decoder as kotlinx.serialization.json.JsonDecoder).decodeJsonElement().jsonObject
        return Event.BoardEv(o["kind"]?.jsonPrimitive?.contentOrNull.orEmpty(), o)
    }
    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Event.BoardEv) =
        encoder.encodeSerializableValue(JsonObject.serializer(), value.raw)
}

/** One thing the browser did. [pic]: there is a small picture of it. */
@Serializable data class BrowserStep(val n: Int = 0, val text: String = "", val at: Long = 0, val pic: Boolean = false)
@Serializable data class BrowserStepsReply(val steps: List<BrowserStep> = emptyList())
@Serializable data class BrowserPicReply(val pic: String? = null)
/** A question of the page itself. [choice]: it can also be refused. */
@Serializable data class BrowserDialog(val text: String = "", val choice: Boolean = false)
/** The field a tap landed in. [kind]: none, text or secret. */
@Serializable data class BrowserField(val kind: String = "none", val label: String = "")
@Serializable data class BrowserFieldReply(val field: BrowserField = BrowserField())
/** A phone that may use the computer. */
@Serializable data class PairedPhone(val phoneId: String, val name: String = "Phone", val addedAt: Long = 0, val lastSeenAt: Long = 0, val you: Boolean = false, val online: Boolean = false)
@Serializable data class PhonesReply(val phones: List<PairedPhone> = emptyList())

/** One choice. [value] is what goes back to the agent. */
@Serializable data class QOption(val value: String, val label: String, val description: String? = null)
/** One question: single or [multi] choice, with an optional free-text companion field [customKey]. */
@Serializable data class QField(
    val key: String, val question: String, val header: String? = null, val multi: Boolean = false,
    val options: List<QOption> = emptyList(), val customKey: String? = null,
)
@Serializable data class Question(val requestId: String, val message: String = "", val fields: List<QField> = emptyList())

object EventSerializer : JsonContentPolymorphicSerializer<Event>(Event::class) {
    override fun selectDeserializer(element: JsonElement): DeserializationStrategy<Event> =
        when (element.jsonObject["kind"]?.jsonPrimitive?.contentOrNull) {
            "state" -> Event.State.serializer()
            "user" -> Event.User.serializer()
            "queued" -> Event.Queued.serializer()
            "queue_cleared" -> Event.QueueCleared.serializer()
            "acp" -> Event.Acp.serializer()
            "permission" -> Event.Permission.serializer()
            "permission_resolved" -> Event.PermissionResolved.serializer()
            "turn_end" -> Event.TurnEnd.serializer()
            "changes" -> Event.Changes.serializer()
            "error" -> Event.Error.serializer()
            "machine" -> Event.MachineEv.serializer()
            "term" -> Event.Term.serializer()
            "term_exit" -> Event.TermExit.serializer()
            "preview_net" -> Event.PreviewNet.serializer()
            "question" -> Event.Question.serializer()
            "question_resolved" -> Event.QuestionResolved.serializer()
            "notice" -> Event.Notice.serializer()
            "update_progress" -> Event.UpdateProgress.serializer()
            "schedule_run" -> Event.ScheduleRunEv.serializer()
            "browser" -> Event.Browser.serializer()
            "memory" -> Event.Memory.serializer()
            "context_tidied" -> Event.ContextTidied.serializer()
            "limit" -> Event.Limit.serializer()
            "failover" -> Event.Failover.serializer()
            in BOARD_EVENT_KINDS -> BoardEventSerializer
            "container_job" -> Event.ContainerJobEv.serializer()
            "container_logs" -> Event.ContainerLogs.serializer()
            "container_logs_end" -> Event.ContainerLogsEnd.serializer()
            else -> Event.Unknown.serializer()
        }
}

data class EventFrame(val sessionId: String?, val seq: Long, val event: Event)

sealed interface Inbound {
    data class Reply(val replyTo: Long, val ok: Boolean, val body: JsonObject, val error: RcError?) : Inbound
    data class EventIn(val frame: EventFrame) : Inbound
    data object Ignored : Inbound
}

/** Parses one daemon frame. Never throws on unknown content. */
fun parseFrame(text: String): Inbound {
    val obj = RcJson.parseToJsonElement(text).jsonObject
    val replyTo = (obj["replyTo"] as? JsonPrimitive)?.longOrNull
    if (replyTo != null) {
        val ok = (obj["ok"] as? JsonPrimitive)?.contentOrNull == "true"
        val err = obj["error"]?.takeIf { it !is JsonNull }?.let { RcJson.decodeFromJsonElement(RcError.serializer(), it) }
        return Inbound.Reply(replyTo, ok, obj, err)
    }
    if ((obj["type"] as? JsonPrimitive)?.contentOrNull == "event") {
        val sid = (obj["sessionId"] as? JsonPrimitive)?.contentOrNull
        val seq = (obj["seq"] as? JsonPrimitive)?.longOrNull ?: 0L
        val ev = obj["event"]?.let { RcJson.decodeFromJsonElement(EventSerializer, it) } ?: Event.Unknown()
        return Inbound.EventIn(EventFrame(sid, seq, ev))
    }
    return Inbound.Ignored
}

/** Decode a reply body into a typed result. */
fun <T> Inbound.Reply.decode(s: KSerializer<T>): T = RcJson.decodeFromJsonElement(s, body)

/** An attachment the phone sends with a prompt (daemon: Attachment). */
data class OutAttachment(val kind: String, val mime: String? = null, val dataB64: String? = null, val path: String? = null, val name: String? = null)

fun attachmentsJson(list: List<OutAttachment>): kotlinx.serialization.json.JsonArray = kotlinx.serialization.json.buildJsonArray {
    list.forEach { a ->
        add(kotlinx.serialization.json.buildJsonObject {
            put("kind", kotlinx.serialization.json.JsonPrimitive(a.kind))
            a.mime?.let { put("mime", kotlinx.serialization.json.JsonPrimitive(it)) }
            a.dataB64?.let { put("dataB64", kotlinx.serialization.json.JsonPrimitive(it)) }
            a.path?.let { put("path", kotlinx.serialization.json.JsonPrimitive(it)) }
            a.name?.let { put("name", kotlinx.serialization.json.JsonPrimitive(it)) }
        })
    }
}
