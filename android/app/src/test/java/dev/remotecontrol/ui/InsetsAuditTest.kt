package dev.remotecontrol.ui

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.pairing.ManualPairScreen
import dev.remotecontrol.ui.components.AttachmentPreview
import dev.remotecontrol.ui.components.ChatComposer
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.smallPhone
import dev.remotecontrol.ui.screens.NewSessionSheet
import dev.remotecontrol.ui.screens.SessionsScreen
import dev.remotecontrol.ui.screens.session.ChatTab
import dev.remotecontrol.ui.theme.Graphite
import dev.remotecontrol.ui.theme.Paper
import dev.remotecontrol.ui.theme.Rc
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Every screen with an input or a bottom bar, in the space a keyboard leaves on a small phone with large text. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h380dp")
class InsetsAuditTest {
    @get:Rule val rule = createComposeRule()
    @After fun reset() { Rc.palette = Graphite }

    private val sum = SessionSummary("s1", "Fix checkout total rounding", "/p/storefront", "storefront", cli = "claude", askBefore = AskBefore.risky,
        state = SessionState.working, createdAt = "x", updatedAt = "x")
    private val longText = (1..80).joinToString("\n") { "line $it of a long message" }
    private fun SemanticsNodeInteraction.visible() = assertIsDisplayed()

    @Test fun chatComposerWithLongDraftAndAttachments() {
        rule.smallPhone {
            RcScreen(bottom = {
                ChatComposer(longText, {}, "Reply", true, {}, List(4) { AttachmentPreview("shot-$it.png", true) }, {}, {})
            }) { ChatTab(SessionUi(sum, timeline = List(200) { Item.UserMsg("u$it", "message $it") })) }
        }
        rule.onNodeWithContentDescription("Send").visible()
        rule.onNodeWithContentDescription("Attach").visible()
    }

    @Test fun newSessionSheetStartButton() {
        rule.smallPhone {
            NewSessionSheet("/p/storefront", listOf(CliInfo("claude", "Claude Code", true, loggedIn = true)), "claude", AskBefore.risky,
                initialTask = longText, onDismiss = {}, onBrowse = {}, onStarted = {})
        }
        rule.onNodeWithTag("start-session").visible()
    }

    @Test fun manualPairButton() {
        rule.smallPhone { ManualPairScreen(onPaired = {}, onBack = {}) }
        rule.onNodeWithText("Pair").visible()
    }

    @Test fun sessionsSearchField() {
        rule.smallPhone { SessionsScreen(AppState(sessions = List(40) { i -> sum.copy(id = "s$i", title = "Session $i") }.associate { it.id to SessionUi(it) }), {}, {}, {}) }
        rule.onNodeWithTag("sessions-search").visible()
    }

    /** Review Focus 5: switching theme mid-stream doesn't crash or jump. */
    @Test fun themeSwitchWhileStreamingKeepsPosition() {
        val ui = SessionUi(sum, timeline = List(2000) { Item.UserMsg("u$it", "message $it") })
        rule.smallPhone { ChatTab(ui) }
        val before = rule.onAllNodesWithText("message 1999").fetchSemanticsNodes().size
        rule.runOnIdle { Rc.palette = Paper }
        rule.waitForIdle()
        assertEquals(before, rule.onAllNodesWithText("message 1999").fetchSemanticsNodes().size)
        assertEquals(1, before)
    }
}
