package dev.remotecontrol.ui

import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.model.UsageDay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import dev.remotecontrol.model.Conn
import java.time.Instant

class HomeModelTest {
    private val now = Instant.parse("2026-12-04T12:00:00Z").toEpochMilli()
    private fun s(id: String, st: SessionState, updated: String = "2026-12-04T11:58:00Z") =
        SessionUi(SessionSummary(id, id, "/p", "p", cli = "kiro", state = st, createdAt = updated, updatedAt = updated))

    @Test fun groupsSessionsIntoNeedsYouAndRunning() {
        val st = AppState(sessions = listOf(
            s("a", SessionState.needs_you), s("b", SessionState.working), s("c", SessionState.done),
            s("d", SessionState.done, "2026-12-04T10:00:00Z"), s("e", SessionState.ended), s("f", SessionState.error),
        ).associateBy { it.summary.id })
        val m = homeModel(st, now)
        assertEquals(listOf("a"), m.needsYou.map { it.id })
        assertEquals(setOf("b", "c", "f"), m.running.map { it.id }.toSet())
        assertEquals(6, m.sessionCount)
    }

    @Test fun usageWithoutCreditsFallsBackToPrompts() {
        val days = (1..7).map { UsageDay("2026-11-2$it", prompts = it, activeMinutes = it * 10) }
        val m = homeModel(AppState(usage = days), now)
        assertNull(m.creditsToday)
        assertEquals(7, m.promptsToday)
        assertEquals(7, m.bars.size)
        assertEquals(1f, m.bars.last(), 0.001f)
        assertEquals(1f / 7, m.bars.first(), 0.001f)
    }

    @Test fun creditsShownWhenReported() {
        val m = homeModel(AppState(usage = listOf(UsageDay("2026-12-04", credits = 42.8, prompts = 3))), now)
        assertEquals(42.8, m.creditsToday!!, 0.001)
    }
}

class HomeModelCostTest {
    @Test fun costShownWhenTheCliReportsIt() {
        val days = listOf(UsageDay("2026-12-03", costUsd = 1.0, prompts = 9), UsageDay("2026-12-04", costUsd = 0.25, tokens = 32000, prompts = 2))
        val m = homeModel(AppState(usage = days), java.time.Instant.parse("2026-12-04T12:00:00Z").toEpochMilli())
        assertEquals(0.25, m.costToday!!, 0.001)
        assertEquals(32000L, m.tokensToday)
        assertEquals(listOf(1f, 0.25f), m.bars)
    }

    private fun machine(lid: Boolean) = dev.remotecontrol.model.Machine("m", "MacBook Pro", awake = dev.remotecontrol.model.AwakeStatus(true, lid, "pmset"),
        tunnel = dev.remotecontrol.model.TunnelStatus("https://a.trycloudflare.com", true))

    @Test fun sublineDescribesTunnelLatencyAndLid() {
        assertEquals("Cloudflare tunnel · 48 ms · lid-close protected", homeSubline(machine(true), Conn.Online(48)))
        assertEquals("Cloudflare tunnel · 48 ms · keep the lid open", homeSubline(machine(false), Conn.Online(48)))
        val openOnly = machine(false).let { it.copy(awake = it.awake.copy(lidWanted = false)) }
        assertEquals("Cloudflare tunnel · 48 ms · open-lid only", homeSubline(openOnly, Conn.Online(48)))
        assertEquals("Can't reach it — if the computer restarted, run rc pair and scan again", homeSubline(machine(true), Conn.Unreachable(0, asleepLikely = true, addressGone = true)))
        assertEquals("Computer asleep", homeSubline(machine(true), Conn.Unreachable(0, asleepLikely = true)))
    }

    @Test fun sessionMetaNamesToolStateAndAge() {
        val now = java.time.Instant.parse("2026-12-04T12:04:00Z").toEpochMilli()
        val sum = SessionSummary("a", "a", "/p", "p", cli = "claude", state = SessionState.needs_you, createdAt = "x", updatedAt = "2026-12-04T11:58:00Z")
        assertEquals("Claude Code · needs approval · 6m", sessionMeta(sum, now))
        assertEquals("kiro-cli · done · 2h", sessionMeta(sum.copy(cli = "kiro", state = SessionState.done, updatedAt = "2026-12-04T10:00:00Z"), now))
    }
}
