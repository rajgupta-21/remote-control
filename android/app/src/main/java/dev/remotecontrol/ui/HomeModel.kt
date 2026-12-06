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
    )
}

private val TOOL_NAMES = mapOf("claude" to "Claude Code", "kiro" to "kiro-cli")

/** The line under the computer's name on Home: how it's connected and whether it survives the lid closing. */
fun homeSubline(m: Machine?, c: Conn): String = when (c) {
    is Conn.Online -> listOfNotNull(
        if (m?.tunnel?.url != null) "Cloudflare tunnel" else "Connected",
        c.latencyMs?.let { "$it ms" },
        m?.let { when { !it.awake.lidWanted -> "open-lid only"; it.awake.lidProtected -> "lid-close protected"; else -> "keep the lid open" } },
    ).joinToString(" · ")
    Conn.Connecting -> "Connecting…"
    is Conn.Unreachable -> when {
        c.addressGone -> "Can't reach it — if the computer restarted, run rc pair and scan again"
        c.asleepLikely -> "Computer asleep"
        else -> "Can't reach it"
    }
    is Conn.Rejected -> "Not paired — pair again in Settings"
    Conn.Unpaired -> "No computer paired"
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

fun age(ms: Long): String {
    val m = ms / 60_000
    return when {
        m < 1 -> "now"
        m < 60 -> "${m}m"
        m < 60 * 24 -> "${m / 60}h"
        else -> "${m / (60 * 24)}d"
    }
}
