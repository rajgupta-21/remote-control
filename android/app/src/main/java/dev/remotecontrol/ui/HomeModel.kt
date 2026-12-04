package dev.remotecontrol.ui

import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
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
