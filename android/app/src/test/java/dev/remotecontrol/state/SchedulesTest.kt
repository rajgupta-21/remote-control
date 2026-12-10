package dev.remotecontrol.state

import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.RuleKind
import dev.remotecontrol.model.Schedule
import dev.remotecontrol.model.ScheduleRule
import dev.remotecontrol.model.ScheduleRun
import dev.remotecontrol.model.ScheduleStep
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SchedulesTest {
    @Test fun cronPresetsBuildTheDocumentedStrings() {
        assertEquals("*/15 * * * *", buildCron(CronPreset.EveryMinutes(15)))
        assertEquals("30 7 * * *", buildCron(CronPreset.Daily(7, 30)))
        assertEquals("0 9 * * 1-5", buildCron(CronPreset.Weekdays(9, 0)))
        assertEquals("5 18 * * 1,3,5", buildCron(CronPreset.Weekly(setOf(5, 1, 3), 18, 5)))
        assertEquals("0 0 1 * *", buildCron(CronPreset.Custom("  0  0 1 * * ")))
    }

    @Test fun cronStringsReadBackIntoTheirPreset() {
        listOf(CronPreset.EveryMinutes(10), CronPreset.Daily(2, 0), CronPreset.Weekdays(9, 30), CronPreset.Weekly(setOf(0, 6), 10, 15))
            .forEach { assertEquals(it, parseCron(buildCron(it))) }
        assertEquals(CronPreset.Custom("0 0 1 * *"), parseCron("0 0 1 * *"))
        assertEquals(CronPreset.Custom("nonsense"), parseCron("nonsense"))
        assertEquals(CronPreset.Weekly(setOf(0), 9, 0), parseCron("0 9 * * 7")) // 7 is Sunday too
    }

    @Test fun cronWordsMatchTheDaemon() {
        assertEquals("Every 5 minutes", describeCron("*/5 * * * *"))
        assertEquals("Every day at 02:00", describeCron("0 2 * * *"))
        assertEquals("Weekdays at 09:05", describeCron("5 9 * * 1-5"))
        assertEquals("Mon, Fri at 17:00", describeCron("0 17 * * 1,5"))
        assertEquals("Custom: 0 0 1 * *", describeCron("0 0 1 * *"))
    }

    @Test fun timesParse() {
        assertEquals(9 to 5, parseHm("09:05"))
        assertEquals(7 to 0, parseHm("7:00"))
        assertNull(parseHm("24:00")); assertNull(parseHm("9")); assertNull(parseHm("09:60"))
    }

    @Test fun requestBodiesUseScheduleIdAndRunIdNeverId() {
        assertEquals(mapOf("scheduleId" to JsonPrimitive("s1")), ScheduleBodies.byId("s1"))
        assertEquals(mapOf("scheduleId" to JsonPrimitive("s1"), "enabled" to JsonPrimitive(false)), ScheduleBodies.enabled("s1", false))
        assertEquals(mapOf("runId" to JsonPrimitive("r1")), ScheduleBodies.cancelRun("r1"))
        assertEquals(mapOf("paused" to JsonPrimitive(true)), ScheduleBodies.paused(true))
        assertEquals(emptyMap<String, Any>(), ScheduleBodies.listRuns(null))
        assertEquals(mapOf("scheduleId" to JsonPrimitive("s1"), "limit" to JsonPrimitive(20)), ScheduleBodies.listRuns("s1", 20))
        assertEquals(mapOf("enabled" to JsonPrimitive(true), "at" to JsonPrimitive("07:30")), ScheduleBodies.morningReport(true, "07:30"))
        val save = ScheduleBodies.save(Schedule(id = "s1", name = "N"))
        assertEquals(setOf("schedule"), save.keys)
        assertEquals(JsonPrimitive("s1"), save["schedule"]!!.jsonObject["id"])
    }

    @Test fun runsListUpdatesLive() {
        val a = ScheduleRun("a", "s1", startedAt = "2026-12-10T01:00:00Z", state = "done")
        val b = ScheduleRun("b", "s1", startedAt = "2026-12-10T02:00:00Z", state = "running")
        val list = listOf(b, a)
        assertEquals(listOf(b.copy(state = "failed"), a), list.withRun(b.copy(state = "failed")))
        val c = ScheduleRun("c", "s2", startedAt = "2026-12-10T03:00:00Z")
        assertEquals(listOf(c, b, a), list.withRun(c))
        assertEquals(list, list.withRun(c, scheduleId = "s1")) // another schedule's run stays out
    }

    @Test fun scheduleLastRunFollowsTheNewestRun() {
        val s = Schedule(id = "s1", lastRun = ScheduleRun("a", "s1", startedAt = "2026-12-10T01:00:00Z"))
        val newer = ScheduleRun("b", "s1", startedAt = "2026-12-10T02:00:00Z", state = "running")
        assertEquals(newer, listOf(s).withRun(newer).single().lastRun)
        val older = ScheduleRun("z", "s1", startedAt = "2026-12-09T00:00:00Z")
        assertEquals("a", listOf(s).withRun(older).single().lastRun?.id)
        assertEquals("a", listOf(s).withRun(ScheduleRun("q", "other", startedAt = "2027")).single().lastRun?.id)
    }

    @Test fun nothingAlwaysMeansWorktree() {
        assertTrue(worktreeFor(AskBefore.nothing, false))
        assertFalse(worktreeFor(AskBefore.risky, false))
        assertTrue(worktreeFor(AskBefore.risky, true))
        val ok = Schedule(name = "n", cwd = "/p", cli = "claude", steps = listOf(ScheduleStep("go")), rule = ScheduleRule(RuleKind.TIME, cron = "0 9 * * *"))
        assertNull(scheduleProblem(ok))
        assertNotNull(scheduleProblem(ok.copy(askBefore = AskBefore.nothing, worktree = false)))
        assertNull(scheduleProblem(ok.copy(askBefore = AskBefore.nothing, worktree = true)))
        assertNotNull(scheduleProblem(ok.copy(steps = listOf(ScheduleStep(" ")))))
        assertNotNull(scheduleProblem(ok.copy(rule = ScheduleRule(RuleKind.TEST_FAIL, command = "npm test", everyMinutes = 2))))
    }

    @Test fun timesShowInTheComputersZone() {
        val now = Instant.parse("2026-12-10T12:00:00Z")
        val tokyo = ZoneId.of("Asia/Tokyo") // 21:00 there
        assertEquals("Tomorrow 09:00", formatWhen("2026-12-11T00:00:00Z", tokyo, now))
        assertEquals("Today 23:30", formatWhen("2026-12-10T14:30:00Z", tokyo, now))
        assertEquals("Today 14:30", formatWhen("2026-12-10T14:30:00Z", ZoneId.of("UTC"), now))
        assertNull(formatWhen("not a time", tokyo, now))
        assertEquals(ZoneId.systemDefault(), zoneOf("Not/AZone"))
    }
}
