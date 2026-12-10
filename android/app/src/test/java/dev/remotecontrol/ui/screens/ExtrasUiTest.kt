package dev.remotecontrol.ui.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.MorningReport
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.RecapItem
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
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId

/** Phase 7 extras: session board, recap on Home, next scheduled run, webhook schedules. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ExtrasUiTest {
    @get:Rule val rule = createComposeRule()
    private val oldSecret = "a".repeat(64)
    private val newSecret = "b".repeat(64)

    private fun count(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size
    private fun SemanticsNodeInteraction.tap() = performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun sum(id: String, st: SessionState, files: Int = 0, schedule: ScheduleTag? = null) = SessionSummary(
        id, "Title $id", "/p/shop", "shop", cli = "claude", state = st, createdAt = "2026-12-10T10:00:00Z", updatedAt = "2026-12-10T10:00:00Z",
        filesChanged = files, added = files * 3, removed = files, schedule = schedule,
    )

    // ---- session board ----

    private val sessions = AppState(sessions = listOf(
        sum("w", SessionState.working, schedule = ScheduleTag("s1", "Nightly", "r1")),
        sum("n", SessionState.needs_you),
        sum("r", SessionState.done, files = 2),
        sum("f", SessionState.ended),
    ).associate { it.id to SessionUi(it) })

    @Test fun listShowsTheBoardToggle() {
        var board: Boolean? = null
        rule.smallPhone { SessionsScreen(sessions, onOpen = {}, onNew = {}, onNavigate = {}, board = false, onBoardChange = { board = it }) }
        assertEquals(0, count("session-board"))
        rule.onNodeWithContentDescription("Show as board").performClick()
        assertEquals(true, board)
    }

    @Test fun boardShowsColumnsAndOpensACard() {
        var opened = ""
        var board: Boolean? = null
        rule.smallPhone { SessionsScreen(sessions, onOpen = { opened = it }, onNew = {}, onNavigate = {}, board = true, onBoardChange = { board = it }) }
        rule.onNodeWithTag("session-board").assertIsDisplayed()
        rule.onNodeWithTag("board-count-Working", useUnmergedTree = true).assertTextEquals("1")
        rule.onNodeWithTag("board-count-NeedsYou", useUnmergedTree = true).assertTextEquals("1")
        rule.onNodeWithText("Nightly", useUnmergedTree = true).assertExists() // schedule tag on the card
        rule.onNodeWithTag("board-card-w").performClick()
        assertEquals("w", opened)
        rule.onNodeWithContentDescription("Show as list").performClick()
        assertEquals(false, board)
    }

    // ---- recap on Home ----

    private val recap = listOf(
        RecapItem("a", "Tidy CSS", "shop", "done", prompts = 1, toolCalls = 4, filesChanged = 2, last = "All tidy."),
        RecapItem("b", "Fix login", "api", "needs_you", needsYou = true, last = "Can I run the migration?"),
    )

    @Test fun recapListsNeedingYouFirstAndOpensTheSession() {
        var opened = ""
        rule.smallPhone { HomeScreen(AppState(conn = Conn.Online(5)), null, null, onOpen = { opened = it }, onNewSession = {}, onNavigate = {}, recap = recap) }
        rule.onNodeWithText("While you were away").assertIsDisplayed()
        val b = rule.onNodeWithTag("recap-b").fetchSemanticsNode().boundsInRoot.top
        val a = rule.onNodeWithTag("recap-a").fetchSemanticsNode().boundsInRoot.top
        assertTrue("needing-you first", b < a)
        rule.onNodeWithText("1 prompt · 4 tool calls · 2 files").assertExists()
        rule.onNodeWithText("Can I run the migration?").assertExists()
        rule.onNodeWithText("api · Needs you").assertExists()
        rule.onNodeWithTag("recap-a").performClick()
        assertEquals("a", opened)
    }

    @Test fun recapCanBeDismissed() {
        var dismissed = false
        rule.smallPhone { HomeScreen(AppState(), null, null, onOpen = {}, onNewSession = {}, onNavigate = {}, recap = recap, onDismissRecap = { dismissed = true }) }
        rule.onNodeWithContentDescription("Dismiss while you were away").performClick()
        assertTrue(dismissed)
    }

    @Test fun noRecapNoCard() {
        rule.smallPhone { HomeScreen(AppState(), null, null, onOpen = {}, onNewSession = {}, onNavigate = {}) }
        assertEquals(0, count("recap"))
    }

    // ---- next scheduled run ----

    @Test fun nextRunRowInTheComputersZoneOpensSchedules() {
        var schedules = false
        val st = AppState(machine = Machine("m", "mac", features = listOf(Feature.SCHEDULES), nextRun = "2099-01-05T02:00:00Z"))
        rule.smallPhone { HomeScreen(st, null, null, onOpen = {}, onNewSession = {}, onNavigate = {}, scheduleTimeZone = "Asia/Kolkata", onOpenSchedules = { schedules = true }) }
        rule.onNodeWithText("Next scheduled run: Mon 5 Jan 07:30").assertIsDisplayed()
        rule.onNodeWithTag("next-run").performClick()
        assertTrue(schedules)
    }

    @Test fun noNextRunNoRow() {
        rule.smallPhone { HomeScreen(AppState(machine = Machine("m", "mac", features = listOf(Feature.SCHEDULES))), null, null, onOpen = {}, onNewSession = {}, onNavigate = {}) }
        assertEquals(0, count("next-run"))
    }

    @Test fun nextRunText() {
        assertEquals("Mon 5 Jan 02:00", nextRunText("2099-01-05T02:00:00Z", "UTC"))
        assertNull(nextRunText(null, "UTC"))
    }

    // ---- webhook schedules ----

    private class Fake(val reply: SchedulesReply = SchedulesReply()) : SchedulesSource {
        override val runs = MutableSharedFlow<ScheduleRun>()
        val saves = mutableListOf<Schedule>()
        override suspend fun list() = reply
        override suspend fun save(s: Schedule): Schedule {
            saves += s
            val rule = if (s.rule.kind == RuleKind.WEBHOOK) ScheduleRule(RuleKind.WEBHOOK, secret = if (s.rule.rotate == true || s.rule.secret == null) "b".repeat(64) else s.rule.secret) else s.rule
            return s.copy(id = s.id ?: "new1", rule = rule)
        }
        override suspend fun delete(scheduleId: String) {}
        override suspend fun setEnabled(scheduleId: String, enabled: Boolean) = reply.schedules.first { it.id == scheduleId }
        override suspend fun setPaused(paused: Boolean) {}
        override suspend fun runNow(scheduleId: String) = ScheduleRun("r", scheduleId)
        override suspend fun cancelRun(runId: String) {}
        override suspend fun listRuns(scheduleId: String?) = emptyList<ScheduleRun>()
        override suspend fun setReport(enabled: Boolean, at: String) = MorningReport(enabled, at)
        override suspend fun latestReport(): ScheduleReport? = null
        override suspend fun projects() = listOf(Project("/p/shop", "shop"))
    }

    private val clis = listOf(CliInfo("claude", "Claude Code", installed = true, loggedIn = true))
    private val hook = Schedule(id = "s1", name = "On deploy", cwd = "/p/shop", cli = "claude", steps = listOf(ScheduleStep("check the deploy")),
        rule = ScheduleRule(RuleKind.WEBHOOK, secret = oldSecret))

    private fun edit(initial: Schedule, src: Fake, webhooks: Boolean = true, changed: MutableList<Schedule> = mutableListOf()) = rule.smallPhone {
        ScheduleEditSheet(initial, clis, ZoneId.of("UTC"), src, onDismiss = {}, onSaved = {}, onDeleted = {},
            webhooks = webhooks, tunnelUrl = "https://t.example", onChanged = { changed += it })
    }

    @Test fun webhookRuleHiddenWithoutTheFeature() {
        edit(Schedule(cwd = "/p/shop", cli = "claude", steps = listOf(ScheduleStep("x"))), Fake(), webhooks = false)
        rule.onNodeWithTag("rule-Commit").assertExists()
        assertEquals(0, count("rule-Webhook"))
    }

    @Test fun newWebhookScheduleSavesKindWebhookWithoutSecret() {
        val src = Fake()
        edit(Schedule(name = "Hook", cwd = "/p/shop", cli = "claude", steps = listOf(ScheduleStep("x"))), src)
        rule.onNodeWithTag("rule-Webhook").tap()
        rule.onNodeWithTag("webhook-unsaved", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("save-schedule").tap()
        rule.waitUntil(3_000) { src.saves.isNotEmpty() }
        assertEquals(ScheduleRule(RuleKind.WEBHOOK), src.saves.single().rule)
    }

    @Test fun editingShowsAddressAndSecretAndKeepsTheSecret() {
        val src = Fake()
        edit(hook, src)
        rule.onNodeWithTag("webhook-url", useUnmergedTree = true).assertTextEquals("https://t.example/hook/s1")
        rule.onNodeWithTag("webhook-secret", useUnmergedTree = true).assertTextEquals(oldSecret)
        rule.onNodeWithTag("copy-hook-url", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("copy-hook-secret", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("X-RC-Signature", substring = true).assertExists()
        rule.onNodeWithTag("schedule-name").performTextReplacement("On deploy (prod)")
        rule.onNodeWithTag("save-schedule").tap()
        rule.waitUntil(3_000) { src.saves.isNotEmpty() }
        assertEquals(ScheduleRule(RuleKind.WEBHOOK, secret = oldSecret), src.saves.single().rule)
        assertEquals("On deploy (prod)", src.saves.single().name)
    }

    @Test fun newSecretAsksByNameThenSendsRotate() {
        val src = Fake()
        val changed = mutableListOf<Schedule>()
        edit(hook, src, changed = changed)
        rule.onNodeWithTag("rotate-secret", useUnmergedTree = true).tap()
        rule.onNodeWithText("New secret for “On deploy”?").assertExists()
        assertTrue(src.saves.isEmpty())
        rule.onNodeWithTag("confirm-rotate").performClick()
        rule.waitUntil(3_000) { src.saves.isNotEmpty() }
        assertEquals(ScheduleRule(RuleKind.WEBHOOK, rotate = true), src.saves.single().rule)
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        rule.onNodeWithTag("webhook-secret", useUnmergedTree = true).assertTextEquals(newSecret)
    }

    @Test fun scheduleCardOffersCopyForWebhooks() {
        val src = Fake(SchedulesReply(listOf(hook), timeZone = "UTC"))
        rule.smallPhone { SchedulesPane(clis, onOpenSessionStub, source = src, webhooks = true, tunnelUrl = "https://t.example") }
        rule.waitUntil(3_000) { count("schedule-s1") > 0 }
        rule.onNodeWithTag("webhook-url", useUnmergedTree = true).assertTextEquals("https://t.example/hook/s1")
        rule.onNodeWithTag("copy-hook-secret", useUnmergedTree = true).assertExists()
        assertEquals(0, count("webhook-secret")) // the secret itself is not printed on the card
        rule.onNodeWithText("When its webhook is called").assertExists()
    }

    @Test fun webhookRunsSayWebhook() {
        rule.smallPhone { RunRow(ScheduleRun("r1", "s1", "On deploy", trigger = "webhook", startedAt = "2026-12-10T10:00:00Z", state = "done"), ZoneId.of("UTC"),
            showName = false, divider = false, onOpenSession = {}, onStop = null) }
        rule.onNodeWithText("Webhook").assertExists()
    }

    private val onOpenSessionStub: (String) -> Unit = {}
}
