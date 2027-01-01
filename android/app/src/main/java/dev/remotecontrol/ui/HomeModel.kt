package dev.remotecontrol.ui

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import java.time.Instant

data class HomeModel(
    val machineName: String?,
    val conn: Conn,
    val creditsToday: Double?,
    val costToday: Double?,
    val tokensToday: Long?,
    val promptsToday: Int,
    val bars: List<Float>,
    val dayLabels: List<String>,
    val needsYou: List<SessionSummary>,
    val running: List<SessionSummary>,
    val sessionCount: Int,
    /** Recently used sessions that are neither waiting nor running (idle, finished a while ago), to jump back into. */
    val recent: List<SessionSummary> = emptyList(),
)

private fun epoch(iso: String): Long = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)

fun homeModel(s: AppState, now: Long = System.currentTimeMillis()): HomeModel {
    val all = s.sessions.values.map { it.summary }.sortedByDescending { it.updatedAt }
    val running = all.filter {
        it.state == SessionState.working || it.state == SessionState.starting || it.state == SessionState.error ||
            (it.state == SessionState.done && now - epoch(it.updatedAt) <= Constants.RECENT_DONE_MS)
    }
    val days = s.usage.takeLast(Constants.USAGE_DAYS)
    val useCost = days.any { it.costUsd != null }
    val useCredits = !useCost && days.any { it.credits != null }
    val values = days.map {
        when {
            useCost -> (it.costUsd ?: 0.0).toFloat()
            useCredits -> (it.credits ?: 0.0).toFloat()
            else -> it.prompts.toFloat()
        }
    }
    val max = values.maxOrNull()?.takeIf { it > 0f } ?: 1f
    val today = days.lastOrNull()
    return HomeModel(
        machineName = s.machine?.name,
        conn = s.conn,
        creditsToday = today?.credits,
        costToday = today?.costUsd,
        tokensToday = today?.tokens,
        promptsToday = today?.prompts ?: 0,
        bars = values.map { it / max },
        dayLabels = days.map { d -> runCatching { java.time.LocalDate.parse(d.date).dayOfWeek.name.take(1) }.getOrDefault("") },
        needsYou = all.filter { it.state == SessionState.needs_you },
        running = running,
        sessionCount = all.size,
        recent = all.filter { it.state != SessionState.needs_you && it.state != SessionState.ended && it !in running }.take(RECENT_COUNT),
    )
}

private const val RECENT_COUNT = 3

/**
 * The session to open a dev server's preview in: previews live in a session's Preview tab. Prefers the newest
 * not-ended session whose folder contains (or is inside) the server's project folder; else the newest not-ended session.
 */
fun previewSessionFor(d: dev.remotecontrol.model.DevServer, sessions: Map<String, dev.remotecontrol.model.SessionUi>): String? {
    val live = sessions.values.map { it.summary }.filter { it.state != SessionState.ended }.sortedByDescending { it.updatedAt }
    val dirs = listOfNotNull(d.project, d.cwd)
    fun related(a: String, b: String) = a == b || a.startsWith("$b/") || b.startsWith("$a/")
    return (live.firstOrNull { s -> dirs.any { related(it, s.cwd) } } ?: live.firstOrNull())?.id
}

private val TOOL_NAMES = mapOf("claude" to "Claude Code", "kiro" to "kiro-cli")

/** The line under the computer's name on Home: how it's connected and whether it survives the lid closing. */
fun homeSubline(m: Machine?, c: Conn): String = when (c) {
    is Conn.Online -> listOfNotNull(
        when { c.via != dev.remotecontrol.model.Route.Tunnel -> "Relay"; m?.tunnel?.url != null -> "Cloudflare tunnel"; else -> "Connected" },
        c.latencyMs?.let { "$it ms" },
        m?.let { when { !it.awake.lidWanted -> "open-lid only"; it.awake.lidProtected -> "lid-close protected"; else -> "keep the lid open" } },
    ).joinToString(" · ")
    Conn.Connecting -> "Connecting…"
    is Conn.Unreachable -> when {
        c.addressGone -> "Can't reach it — if the computer restarted, run rc pair and scan again"
        c.offline -> "Computer offline"
        c.asleepLikely -> "Computer asleep"
        else -> "Can't reach it"
    }
    is Conn.Rejected -> "Not paired — pair again in Settings"
    Conn.Unpaired -> "No computer paired"
}

/** What a session row says under its title; the state only when the row doesn't already show it on the right (see statusWord). */
fun sessionFacts(s: SessionSummary, now: Long = System.currentTimeMillis()): String {
    val state = if (s.state == SessionState.needs_you || s.state == SessionState.error) null else s.state.name
    return listOfNotNull(TOOL_NAMES[s.cli] ?: s.cli, s.branch, state, age(now - epoch(s.updatedAt))).joinToString(" · ")
}

/** "Claude Code · needs approval · 6m" */
fun sessionMeta(s: SessionSummary, now: Long = System.currentTimeMillis()): String {
    val state = when (s.state) {
        SessionState.needs_you -> "needs approval"
        SessionState.working -> "working"
        SessionState.starting -> "starting"
        SessionState.done -> "done"
        SessionState.error -> "failed"
        SessionState.idle -> "idle"
        SessionState.ended -> "ended"
    }
    return listOf(TOOL_NAMES[s.cli] ?: s.cli, state, age(now - epoch(s.updatedAt))).joinToString(" · ")
}

/** "3h ago", "just now"; null when the time can't be read. */
fun agoText(iso: String, now: Long = System.currentTimeMillis()): String? = epoch(iso).takeIf { it > 0 }?.let { age(now - it) }?.let { if (it == "now") "just now" else "$it ago" }

fun age(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> "now"
        m < 60 -> "${m}m"
        m < 60 * 24 -> "${m / 60}h"
        else -> "${m / (60 * 24)}d"
    }
}
