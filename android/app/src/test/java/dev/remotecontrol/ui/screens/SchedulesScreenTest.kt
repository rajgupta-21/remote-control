package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.MorningReport
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.RuleKind
import dev.remotecontrol.model.Schedule
import dev.remotecontrol.model.ScheduleReport
import dev.remotecontrol.model.ScheduleRule
import dev.remotecontrol.model.ScheduleRun
import dev.remotecontrol.model.ScheduleStep
import dev.remotecontrol.model.ScheduleTag
import dev.remotecontrol.model.SchedulesReply
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId

/** A computer that answers from memory and records what it was asked. */
internal open class FakeSchedules(
    var reply: SchedulesReply = SchedulesReply(),
    var runList: List<ScheduleRun> = emptyList(),
) : SchedulesSource {
    override val runs = MutableSharedFlow<ScheduleRun>(extraBufferCapacity = 16)
    val calls = mutableListOf<String>()
    var saved: Schedule? = null
    var saveError: Exception? = null
    var listGate: CompletableDeferred<Unit>? = null
    var listError: Exception? = null
    override suspend fun list(): SchedulesReply { listGate?.await(); listError?.let { throw it }; return reply }
    override suspend fun save(s: Schedule): Schedule { calls += "save"; saveError?.let { throw it }; saved = s; return s.copy(id = s.id ?: "new1") }
    override suspend fun delete(scheduleId: String) { calls += "delete:$scheduleId" }
    override suspend fun setEnabled(scheduleId: String, enabled: Boolean): Schedule {
        calls += "enabled:$scheduleId:$enabled"; return reply.schedules.first { it.id == scheduleId }.copy(enabled = enabled)
    }
    override suspend fun setPaused(paused: Boolean) { calls += "paused:$paused" }
    override suspend fun runNow(scheduleId: String): ScheduleRun { calls += "runNow:$scheduleId"; return ScheduleRun("r-now", scheduleId, state = "running", startedAt = "2026-12-10T12:00:00Z") }
    override suspend fun cancelRun(runId: String) { calls += "cancel:$runId" }
    override suspend fun listRuns(scheduleId: String?) = runList.filter { scheduleId == null || it.scheduleId == scheduleId }
    override suspend fun setReport(enabled: Boolean, at: String): MorningReport { calls += "report:$enabled:$at"; return MorningReport(enabled, at) }
    override suspend fun latestReport(): ScheduleReport? = null
    override suspend fun projects() = listOf(Project("/p/shop", "shop"))
}

/** Always tomorrow (UTC) at 02:00, so "Next: Tomorrow 02:00" holds whatever day the tests run. */
private val tomorrowAt2Utc = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1).atTime(2, 0).toInstant(java.time.ZoneOffset.UTC).toString()

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class SchedulesScreenTest {
    @get:Rule val rule = createComposeRule()
    private val clis = listOf(CliInfo("claude", "Claude Code", installed = true, loggedIn = true))
    private val nightly = Schedule(
        id = "s1", name = "Nightly tests", cwd = "/p/shop", cli = "claude", steps = listOf(ScheduleStep("run the tests and fix failures")),
        rule = ScheduleRule(RuleKind.TIME, cron = "0 2 * * *"), ruleText = "Every day at 02:00", nextRunAt = tomorrowAt2Utc,
        lastRun = ScheduleRun("r0", "s1", "Nightly tests", "time", "2026-12-10T02:00:00Z", state = "failed"),
    )
    private val listed = SchedulesReply(listOf(nightly), timeZone = "UTC")

    private fun waitFor(tag: String) = rule.waitUntil(3_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    // ---- where it lives ----

    @Test fun scheduledFilterOnlyWithTheFeature() {
        rule.smallPhone { SessionsScreen(AppState(machine = Machine("m", "mac")), onOpen = {}, onNew = {}, onNavigate = {}) }
        rule.onNodeWithTag("filter-Worktrees").assertIsDisplayed()
        rule.onAllNodesWithTag("filter-Scheduled").assertCountEquals(0)
    }

    @Test fun scheduledFilterListsSessionsASchedulesStarted() {
        val ran = SessionSummary("a", "Run of nightly", "/p/shop", "shop", cli = "claude", state = SessionState.done, createdAt = "x", updatedAt = "2026-12-18T10:00:00Z",
            schedule = ScheduleTag("s1", "Nightly tests", "r1"))
        val plain = SessionSummary("b", "Plain one", "/p/shop", "shop", cli = "claude", state = SessionState.idle, createdAt = "x", updatedAt = "2026-12-18T11:00:00Z")
        rule.smallPhone { SessionsScreen(AppState(machine = Machine("m", "mac", features = listOf(Feature.SCHEDULES)), sessions = mapOf("a" to SessionUi(ran), "b" to SessionUi(plain))), onOpen = {}, onNew = {}, onNavigate = {}) }
        rule.onNodeWithTag("filter-Scheduled").performClick()
        rule.onNodeWithText("Run of nightly").assertIsDisplayed()
        rule.onNodeWithText("Plain one").assertDoesNotExist()
    }

    @Test fun scheduledSessionsNewestFirst() {
        fun s(id: String, at: String, tag: Boolean) = SessionSummary(id, id, "/p", "p", cli = "claude", state = SessionState.done, createdAt = "x", updatedAt = at,
            schedule = if (tag) ScheduleTag("s1", "N", "r") else null)
        val out = scheduledSessions(listOf(s("a", "2026-12-18T09:00:00Z", false), s("b", "2026-12-18T10:00:00Z", true), s("c", "2026-12-18T11:00:00Z", true)))
        assertEquals(listOf("c", "b"), out.map { it.id })
    }

    @Test fun sessionRowsShowTheirScheduleTag() {
        val s = SessionSummary("a", "Run of nightly", "/p/shop", "shop", cli = "claude", state = SessionState.working, createdAt = "x", updatedAt = "x",
            schedule = ScheduleTag("s1", "Nightly tests", "r1"))
        rule.smallPhone { SessionsScreen(AppState(sessions = mapOf("a" to SessionUi(s))), onOpen = {}, onNew = {}, onNavigate = {}) }
        rule.onNodeWithTag("schedule-tag", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Nightly tests", useUnmergedTree = true).assertIsDisplayed()
    }

    // ---- list states ----

    private fun pane(src: SchedulesSource, opened: MutableList<String> = mutableListOf()) =
        rule.smallPhone { SchedulesPane(clis, onOpenSession = { opened += it }, source = src) }

    @Test fun loadingThenList() {
        val src = FakeSchedules(listed).apply { listGate = CompletableDeferred() }
        pane(src)
        rule.onNodeWithTag("schedules-loading", useUnmergedTree = true).assertIsDisplayed()
        src.listGate!!.complete(Unit)
        waitFor("schedule-s1")
        rule.onNodeWithText("Nightly tests").assertIsDisplayed()
        rule.onNodeWithText("Next: Tomorrow 02:00", substring = true).assertExists()
        rule.onNodeWithTag("schedule-last-s1", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Failed", useUnmergedTree = true).assertExists()
    }

    @Test fun emptyOffersCreate() {
        pane(FakeSchedules(SchedulesReply()))
        waitFor("schedules-empty")
        rule.onNodeWithText("No schedules yet").assertIsDisplayed()
        rule.onNodeWithText("New schedule").performClick()
        rule.onNodeWithTag("schedule-name").assertExists()
        rule.onNodeWithTag("save-schedule").assertExists()
    }

    @Test fun errorOffersTryAgain() {
        val src = FakeSchedules(listed).apply { listError = RcException("offline", "Not connected to your computer") }
        pane(src)
        waitFor("schedules-error")
        rule.onNodeWithText("Couldn't load schedules").assertIsDisplayed()
        src.listError = null
        rule.onNodeWithText("Try again").performClick()
        waitFor("schedule-s1")
    }

    // ---- wire bodies (through RequestSchedules) ----

    private class Wire {
        val sent = mutableListOf<Pair<String, JsonObject>>()
        fun answer(type: String, body: JsonObject, listed: SchedulesReply): JsonObject {
            sent += type to body
            return when (type) {
                "listSchedules" -> RcJson.encodeToJsonElement(SchedulesReply.serializer(), listed).jsonObject
                "runScheduleNow" -> RcJson.parseToJsonElement("""{"run":{"id":"r2","scheduleId":"s1","state":"running","startedAt":"2026-12-10T12:00:00Z"}}""").jsonObject
                "setScheduleEnabled" -> JsonObject(mapOf("schedule" to RcJson.encodeToJsonElement(Schedule.serializer(), listed.schedules[0].copy(enabled = false))))
                else -> JsonObject(emptyMap())
            }
        }
        fun body(type: String) = sent.last { it.first == type }.second
    }

    @Test fun runNowSendsScheduleId() {
        val wire = Wire()
        pane(RequestSchedules(MutableSharedFlow()) { t, b, _ -> wire.answer(t, b, listed) })
        waitFor("run-now-s1")
        rule.onNodeWithTag("run-now-s1").performClick()
        rule.waitUntil(3_000) { wire.sent.any { it.first == "runScheduleNow" } }
        assertEquals(mapOf("scheduleId" to JsonPrimitive("s1")), wire.body("runScheduleNow"))
        assertFalse("id" in wire.body("runScheduleNow"))
        rule.waitUntil(3_000) { rule.onAllNodesWithText("Running", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun toggleEnabledSendsScheduleIdAndEnabled() {
        val wire = Wire()
        pane(RequestSchedules(MutableSharedFlow()) { t, b, _ -> wire.answer(t, b, listed) })
        waitFor("schedule-enabled-s1")
        rule.onNodeWithTag("schedule-enabled-s1").performClick()
        rule.waitUntil(3_000) { wire.sent.any { it.first == "setScheduleEnabled" } }
        assertEquals(mapOf("scheduleId" to JsonPrimitive("s1"), "enabled" to JsonPrimitive(false)), wire.body("setScheduleEnabled"))
        rule.waitUntil(3_000) { rule.onAllNodesWithText("Off", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun pauseAllSendsPaused() {
        val src = FakeSchedules(listed)
        pane(src)
        waitFor("pause-all")
        rule.onNodeWithTag("pause-all").performClick()
        rule.waitUntil(3_000) { "paused:true" in src.calls }
        rule.onNodeWithText("Paused", useUnmergedTree = true).assertExists()
    }

    // ---- runs ----

    @Test fun runsListUpdatesLiveAndStops() {
        val r1 = ScheduleRun("r1", "s1", "Nightly tests", "manual", "2026-12-10T10:00:00Z", state = "running", sessionId = "sess1")
        val src = FakeSchedules(listed, runList = listOf(r1))
        val opened = mutableListOf<String>()
        rule.smallPhone { RunsSheet("Nightly tests", "s1", ZoneId.of("UTC"), src, onDismiss = {}, onOpenSession = { opened += it }) }
        waitFor("run-r1")
        rule.onNodeWithText("Running", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("stop-r1").performClick()
        rule.waitUntil(3_000) { "cancel:r1" in src.calls }

        // the daemon reports the change: the row updates and Stop goes away
        assertTrue(src.runs.tryEmit(r1.copy(state = "cancelled", message = "stopped from the phone", endedAt = "2026-12-10T10:05:00Z")))
        waitForText("stopped from the phone")
        rule.onNodeWithText("Stopped", useUnmergedTree = true).assertExists()
        rule.onAllNodesWithTag("stop-r1").assertCountEquals(0)

        // a new run of this schedule appears; another schedule's run does not
        assertTrue(src.runs.tryEmit(ScheduleRun("r2", "s1", "Nightly tests", "time", "2026-12-10T11:00:00Z", state = "running")))
        assertTrue(src.runs.tryEmit(ScheduleRun("r3", "s9", "Other", "time", "2026-12-10T11:00:00Z", state = "running")))
        waitFor("run-r2")
        rule.onAllNodesWithTag("run-r3").assertCountEquals(0)

        rule.onNodeWithTag("run-r1").performClick()
        assertEquals(listOf("sess1"), opened)
    }

    @Test fun runsEmpty() {
        rule.smallPhone { RunsSheet("Nightly tests", "s1", ZoneId.of("UTC"), FakeSchedules(listed), onDismiss = {}, onOpenSession = {}) }
        waitFor("runs-empty")
    }

    // ---- edit sheet ----

    private fun edit(initial: Schedule, src: FakeSchedules, saved: MutableList<Schedule> = mutableListOf()) =
        rule.smallPhone { ScheduleEditSheet(initial, clis, ZoneId.of("UTC"), src, onDismiss = {}, onSaved = { saved += it }, onDeleted = {}) }

    @Test fun choosingNothingForcesTheWorktreeAndSaysWhy() {
        val src = FakeSchedules()
        edit(nightly.copy(worktree = false, askBefore = AskBefore.risky), src)
        rule.onAllNodesWithTag("ask-nothing-warning").assertCountEquals(0)
        rule.onNodeWithTag("schedule-worktree").assertIsOff()
        rule.onNodeWithText("Nothing").tap()
        rule.onNodeWithTag("ask-nothing-warning", useUnmergedTree = true).assertExists()
        // the worktree is on and can't be turned off while "Nothing" is chosen
        rule.onNodeWithTag("schedule-worktree").assertIsOn().assertIsNotEnabled()
        rule.onNodeWithTag("save-schedule").performClick()
        rule.waitUntil(3_000) { src.saved != null }
        assertEquals(AskBefore.nothing, src.saved!!.askBefore)
        assertTrue(src.saved!!.worktree)
    }

    @Test fun weekdaysPresetSavesTheDocumentedCron() {
        val src = FakeSchedules()
        edit(nightly, src)
        rule.onNodeWithTag("rule-Weekdays").tap()
        rule.onNodeWithTag("rule-time").performTextReplacement("07:45")
        rule.onNodeWithText("Weekdays at 07:45 · UTC time", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("save-schedule").performClick()
        rule.waitUntil(3_000) { src.saved != null }
        assertEquals(ScheduleRule(RuleKind.TIME, cron = "45 7 * * 1-5"), src.saved!!.rule)
    }

    @Test fun missingPromptIsShownInlineAndNothingIsSent() {
        val src = FakeSchedules()
        edit(dev.remotecontrol.state.newSchedule("/p/shop", "claude").copy(name = "x"), src)
        rule.onNodeWithTag("save-schedule").performClick()
        rule.onNodeWithTag("schedule-error", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Every step needs a prompt.", useUnmergedTree = true).assertExists()
        assertTrue(src.calls.isEmpty())
    }

    @Test fun daemonBadRequestShowsInline() {
        val src = FakeSchedules().apply { saveError = RcException("bad_request", "branch name has characters git does not allow") }
        edit(nightly.copy(rule = ScheduleRule(RuleKind.COMMIT, branch = "main", remote = false)), src)
        rule.onNodeWithTag("save-schedule").performClick()
        waitForText("Couldn't save the schedule. Branch name has characters git does not allow.")
    }

    @Test fun eventRuleSavesCommitBranchAndRemote() {
        val src = FakeSchedules()
        edit(nightly, src)
        rule.onNodeWithTag("rule-Commit").tap()
        rule.onNodeWithTag("rule-branch").performTextReplacement("develop")
        rule.onNodeWithTag("rule-remote").tap()
        rule.onNodeWithTag("save-schedule").performClick()
        rule.waitUntil(3_000) { src.saved != null }
        assertEquals(ScheduleRule(RuleKind.COMMIT, branch = "develop", remote = true), src.saved!!.rule)
    }

    @Test fun stepsCanBeAddedAndPassTheirResult() {
        val src = FakeSchedules()
        edit(nightly, src)
        rule.onNodeWithTag("add-step").tap()
        rule.onNodeWithTag("step-prompt-1").performScrollTo().performTextInput("open a PR")
        rule.onNodeWithTag("step-pass-0").tap()
        rule.onNodeWithTag("save-schedule").performClick()
        rule.waitUntil(3_000) { src.saved != null }
        assertEquals(listOf(ScheduleStep("run the tests and fix failures"), ScheduleStep("open a PR", passSummary = true)), src.saved!!.steps)
    }

    @Test fun deleteAsksWithTheScheduleName() {
        val src = FakeSchedules()
        edit(nightly, src)
        rule.onNodeWithTag("delete-schedule").performClick()
        rule.onNodeWithText("Delete “Nightly tests”?", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("confirm-delete").performClick()
        rule.waitUntil(3_000) { "delete:s1" in src.calls }
        assertNotNull(src.calls)
    }
}

/** Scroll into view and click through semantics: the sheet's action bar can cover the bottom edge of the scroll area. */
private fun androidx.compose.ui.test.SemanticsNodeInteraction.tap() =
    performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(n: Int) =
    assertEquals(n, fetchSemanticsNodes().size)
