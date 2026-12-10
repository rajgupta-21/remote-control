package dev.remotecontrol.model

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleProtocolTest {
    private fun event(json: String) = (parseFrame("""{"type":"event","sessionId":null,"seq":0,"event":$json}""") as Inbound.EventIn).frame
    private fun <T> reply(json: String, s: kotlinx.serialization.KSerializer<T>) = (parseFrame("""{"replyTo":1,"ok":true,$json}""") as Inbound.Reply).decode(s)

    @Test fun listSchedulesDecodesEveryField() {
        val r = reply(
            """"schedules":[{"id":"s1","name":"Nightly","cwd":"/p/shop","cli":"claude","steps":[{"prompt":"fix tests","continueOnFailure":true,"passSummary":false},{"prompt":"open a PR","continueOnFailure":false,"passSummary":true}],
            "askBefore":"nothing","worktree":true,"rule":{"kind":"time","cron":"0 2 * * *"},"budget":{"maxMinutes":45,"maxCostUsd":2.5,"maxCostUsdPerDay":10},
            "missed":"run_once","approvalTimeoutMin":20,"enabled":true,"createdAt":"2026-12-01T00:00:00Z","updatedAt":"2026-12-02T00:00:00Z",
            "nextRunAt":"2026-12-11T02:00:00.000Z","ruleText":"Every day at 02:00",
            "lastRun":{"id":"r1","scheduleId":"s1","scheduleName":"Nightly","trigger":"time","startedAt":"2026-12-10T02:00:00Z","endedAt":"2026-12-10T02:10:00Z","state":"done","sessionId":"x1","step":1,
            "steps":[{"state":"done","summary":"fixed 2"},{"state":"done"}],"costUsd":0.42,"filesChanged":3}}],
            "paused":true,"report":{"enabled":true,"at":"07:30"},"timeZone":"Europe/London","maxConcurrent":2""",
            SchedulesReply.serializer(),
        )
        val s = r.schedules.single()
        assertEquals("s1", s.id)
        assertEquals(2, s.steps.size)
        assertTrue(s.steps[0].continueOnFailure)
        assertTrue(s.steps[1].passSummary)
        assertEquals(AskBefore.nothing, s.askBefore)
        assertEquals(ScheduleRule("time", cron = "0 2 * * *"), s.rule)
        assertEquals(ScheduleBudget(45, 2.5, 10.0), s.budget)
        assertEquals("run_once", s.missed)
        assertEquals(20, s.approvalTimeoutMin)
        assertEquals("Every day at 02:00", s.ruleText)
        assertEquals("done", s.lastRun?.state)
        assertEquals(0.42, s.lastRun?.costUsd)
        assertEquals("fixed 2", s.lastRun?.steps?.first()?.summary)
        assertTrue(r.paused)
        assertEquals(MorningReport(true, "07:30"), r.report)
        assertEquals("Europe/London", r.timeZone)
    }

    @Test fun scheduleAndRunToleratesMissingOptionalFields() {
        val r = reply(""""schedules":[{"id":"s2","name":"Watch","cwd":"/p","cli":"kiro","steps":[{"prompt":"x"}],"rule":{"kind":"commit","branch":"main","remote":false},"budget":{"maxMinutes":30},"enabled":false}]""",
            SchedulesReply.serializer())
        val s = r.schedules.single()
        assertNull(s.nextRunAt); assertNull(s.lastRun); assertNull(s.ruleText)
        assertEquals(AskBefore.risky, s.askBefore)
        assertFalse(s.enabled)
        assertEquals("main", s.rule.branch)
        assertNull(s.budget.maxCostUsd)
        assertFalse(r.paused)
        assertEquals(MorningReport(false, "08:00"), r.report)
        val run = reply(""""run":{"id":"r9","state":"running"}""", RunReply.serializer()).run
        assertEquals("r9", run.id)
        assertNull(run.sessionId); assertNull(run.costUsd); assertNull(run.endedAt); assertNull(run.message)
        assertTrue(run.steps.isEmpty())
        assertTrue(run.running)
    }

    @Test fun scheduleRunEventDecodes() {
        val f = event("""{"kind":"schedule_run","scheduleId":"s1","runId":"r1","state":"failed","run":{"id":"r1","scheduleId":"s1","scheduleName":"Nightly","trigger":"manual","startedAt":"t","state":"failed","step":0,"steps":[{"state":"failed"}],"filesChanged":0,"message":"time limit reached"}}""")
        assertNull(f.sessionId)
        val e = f.event as Event.ScheduleRunEv
        assertEquals("s1", e.scheduleId)
        assertEquals("failed", e.state)
        assertEquals("time limit reached", e.run?.message)
    }

    @Test fun scheduleRunEventWithoutRunStillDecodes() {
        val e = event("""{"kind":"schedule_run","scheduleId":"s1","runId":"r1","state":"done"}""").event as Event.ScheduleRunEv
        assertNull(e.run)
    }

    @Test fun machineNextRunAndSessionScheduleAreOptional() {
        val m = RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"mac","nextRun":"2026-12-11T09:00:00Z","features":["schedules"]}""")
        assertEquals("2026-12-11T09:00:00Z", m.nextRun)
        assertTrue(m.has(Feature.SCHEDULES))
        assertNull(RcJson.decodeFromString(Machine.serializer(), """{"id":"m","name":"mac"}""").nextRun)
        val base = """"id":"a","title":"t","cwd":"/c","project":"p","cli":"claude","state":"idle","createdAt":"x","updatedAt":"x""""
        val tagged = RcJson.decodeFromString(SessionSummary.serializer(), """{$base,"schedule":{"id":"s1","name":"Nightly","runId":"r1"}}""")
        assertEquals(ScheduleTag("s1", "Nightly", "r1"), tagged.schedule)
        assertNull(RcJson.decodeFromString(SessionSummary.serializer(), "{$base}").schedule)
    }

    @Test fun morningReportRepliesDecode() {
        val latest = reply(""""report":{"id":"rep1","at":"2026-12-10T08:00:00Z","since":"2026-12-09T08:00:00Z","text":"2 run(s).","runs":[{"id":"r1","state":"done"}]}""", LatestReportReply.serializer())
        assertEquals("2 run(s).", latest.report?.text)
        assertEquals(1, latest.report?.runs?.size)
        assertNull(reply(""""x":1""", LatestReportReply.serializer()).report)
    }

    @Test fun saveJsonDropsDaemonOnlyFieldsAndKeepsIdForEdits() {
        val s = Schedule(id = "s1", name = "N", cwd = "/p", cli = "claude", steps = listOf(ScheduleStep("go")), rule = ScheduleRule("time", cron = "0 9 * * 1-5"),
            nextRunAt = "t", ruleText = "Weekdays at 09:00", createdAt = "c", updatedAt = "u", lastRun = ScheduleRun("r1"))
        val j = s.toSaveJson()
        assertEquals(JsonPrimitive("s1"), j["id"])
        listOf("nextRunAt", "ruleText", "createdAt", "updatedAt", "lastRun").forEach { assertFalse(it, it in j) }
        // defaults are sent so the daemon never guesses
        assertEquals(JsonPrimitive(true), j["enabled"])
        assertEquals(JsonPrimitive(false), j["worktree"])
        assertEquals(JsonPrimitive(30), j["budget"]!!.jsonObject["maxMinutes"])
        assertFalse("maxCostUsd" in j["budget"]!!.jsonObject)
        assertEquals(setOf("kind", "cron"), j["rule"]!!.jsonObject.keys)
        assertFalse("id" in Schedule(name = "new").toSaveJson())
    }
}
