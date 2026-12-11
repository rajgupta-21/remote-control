package dev.remotecontrol.state

import dev.remotecontrol.model.Event
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.ScheduleRun
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// Pure helpers for design boards (feature `boards`): request bodies, the board page bridge and words.

/** The documented request bodies (docs/protocol.md "## Boards"). */
object BoardBodies {
    fun list(cwd: String) = buildJsonObject { put("cwd", cwd) }
    fun listAll() = buildJsonObject { put("all", true) }
    fun create(cwd: String, title: String) = buildJsonObject { put("cwd", cwd); put("title", title.trim()) }
    fun delete(cwd: String, boardId: String) = buildJsonObject { put("cwd", cwd); put("boardId", boardId) }

    /** `boardApply` with one `addFrame` op: an image frame (a captured preview) on a phone-sized frame. */
    fun addImageFrame(cwd: String, boardId: String, title: String, dataUrl: String) = buildJsonObject {
        put("cwd", cwd); put("boardId", boardId)
        put("ops", buildJsonArray {
            add(buildJsonObject {
                put("op", "addFrame")
                put("frame", buildJsonObject {
                    put("title", title)
                    put("device", "phone")
                    put("source", buildJsonObject { put("kind", "image"); put("dataUrl", dataUrl) })
                })
            })
        })
    }
}

/** Longest a frame title may be (daemon limit: 200). */
const val BOARD_TITLE_MAX = 200

/** What the "New board" sheet checks before creating (the daemon checks again). */
fun boardTitleProblem(title: String): String? = when {
    title.isBlank() -> "Give the board a name."
    title.trim().length > BOARD_TITLE_MAX -> "Use at most $BOARD_TITLE_MAX characters."
    else -> null
}

/** "just now", "5 min ago", "3 h ago", "Yesterday", or a date, for a board's last change. */
fun boardUpdatedText(iso: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
    val t = runCatching { Instant.parse(iso) }.getOrNull() ?: return null
    val min = Duration.between(t, now).toMinutes()
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} h ago"
        min < 48 * 60 -> "Yesterday"
        else -> t.atZone(zone).format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
    }
}

/** The subtitle of a board row: frames, open comments and the last change. */
fun boardSubtitle(frames: Int, openComments: Int, updatedAt: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String =
    listOfNotNull(
        "$frames frame${if (frames == 1) "" else "s"}",
        if (openComments > 0) "$openComments open comment${if (openComments == 1) "" else "s"}" else "no open comments",
        boardUpdatedText(updatedAt, now, zone),
    ).joinToString(" · ")

/**
 * The bridge between the board page (`window.RcBridge` in daemon/web/board.html) and the daemon. The page sends
 * `{id, type, ...fields}`; the app adds the project folder and board, sends it over its own connection, and answers
 * with `window.__rcReply(<reply json>)` keeping the page's id as `replyTo`. Pure, so it is testable without a WebView.
 */
object BoardBridge {
    /** Requests that start agents, tunnels or `gh` and may take a while. */
    private val SLOW = setOf("boardAi", "boardBuild", "boardShare", "commentsSend", "commentToTask", "boardApplyTokens", "boardExport", "boardExportSite")
    const val SLOW_TIMEOUT_MS = 60_000L

    /** Board events forwarded to the page (the `board_*` kinds and `schedule_run` for build progress). */
    val FORWARDED = dev.remotecontrol.model.BOARD_EVENT_KINDS + "schedule_run"

    sealed interface Parsed {
        /** Send [type] with [body] (no id or type inside) and answer the page's [id]. [timeoutMs] null = the normal timeout. */
        data class Send(val id: JsonElement, val type: String, val body: JsonObject, val timeoutMs: Long?) : Parsed
        /** Answer at once with [reply] (a malformed request that still has an id). */
        data class Reject(val reply: String) : Parsed
    }

    fun timeoutFor(type: String): Long? = if (type in SLOW) SLOW_TIMEOUT_MS else null

    /**
     * The only requests the board page may make. The app's connection can do far more (terminals, files, git), so
     * anything else is refused here, even though only the board page's own main frame can reach the bridge.
     */
    val ALLOWED = setOf(
        "boardGet", "boardApply", "boardHistory", "boardRestore", "boardExport", "boardExportSite",
        "commentAdd", "commentReply", "commentResolve", "commentsSend", "commentToTask", "frameDecision",
        "boardShare", "boardUnshare", "boardShares", "suggestions", "suggestionDecide",
        "boardAi", "boardAiCancel", "boardBuild", "boardBuildCancel", "boardApplyTokens",
        "designGet", "designList", "newSession", "listRuns",
    )

    /** One message from the page (web message listener). */
    sealed interface Msg {
        data object Ready : Msg
        data class Request(val json: String) : Msg
        data class Copy(val text: String) : Msg
        data class OpenHtml(val name: String, val html: String) : Msg
    }

    /** Reads a page message; null for anything not from the board page's main frame, or malformed. */
    fun message(raw: String, isMainFrame: Boolean): Msg? {
        if (!isMainFrame) return null // design frames and the live-app frame never get here, but be sure
        val o = runCatching { RcJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        return when (str("t")) {
            "ready" -> Msg.Ready
            "request" -> str("json")?.let { Msg.Request(it) }
            "copy" -> str("text")?.let { Msg.Copy(it) }
            "openHtml" -> { val n = str("name"); val h = str("html"); if (n != null && h != null) Msg.OpenHtml(n, h) else null }
            else -> null
        }
    }

    /** App → page message: `{reply: …}` or `{event: …}` (both already JSON). */
    fun toPage(reply: String? = null, event: String? = null): String =
        if (reply != null) """{"reply":$reply}""" else """{"event":$event}"""

    /**
     * Reads one page request: refuses types outside [ALLOWED], and always sets `cwd` and `boardId` to this board's
     * (the page cannot point a request at another folder or board). Never changes `type`. Returns null when there is
     * no id to answer (nothing can be replied).
     */
    fun parse(json: String, cwd: String, boardId: String): Parsed? {
        val o = runCatching { RcJson.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
        val id = o["id"]?.takeIf { it !is JsonNull } ?: return null
        val type = (o["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (type.isNullOrBlank()) return Parsed.Reject(errorReply(id, "bad_request", "The board sent a request without a type."))
        if (type !in ALLOWED) return Parsed.Reject(errorReply(id, "unauthorized", "The board can't do that."))
        val body = buildJsonObject {
            o.forEach { (k, v) -> if (k != "id" && k != "type" && k != "cwd" && k != "boardId") put(k, v) }
            put("cwd", cwd)
            put("boardId", boardId)
        }
        return Parsed.Send(id, type, body, timeoutFor(type))
    }

    /** The daemon's reply object with the page's [id] as `replyTo` (the daemon's own id belongs to the app's connection). */
    fun okReply(id: JsonElement, reply: JsonObject): String =
        JsonObject(reply + ("replyTo" to id) + (if ("ok" in reply) emptyMap() else mapOf("ok" to JsonPrimitive(true)))).toString()

    /** `{replyTo, ok: false, error: {code, message}}` so the page shows the reason instead of waiting forever. */
    fun errorReply(id: JsonElement, code: String?, message: String?): String = buildJsonObject {
        put("replyTo", id)
        put("ok", false)
        put("error", buildJsonObject {
            put("code", code?.takeIf { it.isNotBlank() } ?: "internal")
            put("message", message?.takeIf { it.isNotBlank() } ?: "Something went wrong")
        })
    }.toString()

    /**
     * A JavaScript call `fn && fn("<json>")` with [json] as a safe string literal (also escapes U+2028/2029 for older
     * WebViews). The guard keeps an event that arrives before the page has loaded from throwing.
     */
    fun jsCall(fn: String, json: String): String =
        "$fn && $fn(" + JsonPrimitive(json).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029") + ")"

    /** Transport failures (timeout, offline) reach the page as `internal` with the plain reason; daemon errors keep their code. */
    fun errorCode(code: String?): String = if (code == null || code == "timeout" || code == "offline") "internal" else code

    /** True for a board event the page wants ([FORWARDED] kinds). */
    fun forwards(event: JsonObject): Boolean = (event["kind"] as? JsonPrimitive)?.contentOrNull in FORWARDED

    /** A file name for [name] from the page: no folders, only safe characters, ends in .html, at most 80 characters. */
    fun htmlFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".html")
            .replace(Regex("[^A-Za-z0-9 ._()-]"), "_").trim().trimStart('.').take(75).ifBlank { "board" }
        return "$base.html"
    }

    /** The `schedule_run` event as the daemon sent it, rebuilt from the decoded event (for board build progress). */
    fun scheduleRunEvent(e: Event.ScheduleRunEv): JsonObject = buildJsonObject {
        put("kind", "schedule_run")
        put("scheduleId", e.scheduleId); put("runId", e.runId); put("state", e.state)
        e.run?.let { put("run", RcJson.encodeToJsonElement(ScheduleRun.serializer(), it)) }
    }

    /** True when [event] changes what the Boards list shows (titles, frame and comment counts). */
    fun refreshesList(event: JsonObject): Boolean =
        (event["kind"] as? JsonPrimitive)?.contentOrNull in setOf("board_changed", "board_comment", "board_approval")
}

/** A PNG `data:` URL for an image frame. */
fun pngDataUrl(png: ByteArray): String = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png)

/** PNG bytes for a captured frame stay under this (the daemon's image frame limit is 2 MB of data URL). */
const val CAPTURE_MAX_BYTES = 1_400_000

/** The next scale to try when a PNG at [scale] came out [bytes] long (aims a little under [max]); never below 0.1. */
fun nextCaptureScale(scale: Float, bytes: Int, max: Int = CAPTURE_MAX_BYTES): Float =
    (scale * kotlin.math.sqrt(max.toFloat() / bytes.coerceAtLeast(1)) * 0.9f).coerceIn(0.1f, scale * 0.9f)
