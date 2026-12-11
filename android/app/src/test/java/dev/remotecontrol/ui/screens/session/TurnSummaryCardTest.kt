package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class TurnSummaryCardTest {
    @get:Rule val rule = createComposeRule()

    private val sum = SessionSummary(
        id = "s1", title = "Fix login", cwd = "/p", project = "p", cli = "claude",
        askBefore = AskBefore.risky, state = SessionState.done, createdAt = "x", updatedAt = "x",
    )
    private val card = Item.TurnSummary(
        id = "ts1", stopReason = "end_turn", tools = 5, failedTools = 1, files = listOf("src/login.ts", "src/api.ts"),
        added = 14, removed = 3, testsPassed = false, costUsd = 0.25,
    )

    @Test fun cardShowsWhatTheTurnDidAndOpensTheChanges() {
        var reviewed = 0
        rule.setContent { ChatTab(SessionUi(sum, timeline = listOf(Item.UserMsg("u1", "fix login"), card)), onReviewChanges = { reviewed++ }) }
        rule.onNodeWithText("Done").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("2 files changed · +14 −3", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Tests failed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("5 steps · 1 failed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("$0.25", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Review changes").assertDoesNotExist()
        rule.onNodeWithTag("turn-summary").assertHasClickAction().performClick()
        assertEquals(1, reviewed)
    }

    @Test fun noFilesMeansTheCardIsNotTappable() {
        val quiet = card.copy(files = emptyList(), added = 0, removed = 0, testsPassed = true, costUsd = null, failedTools = 0, tools = 2)
        rule.setContent { ChatTab(SessionUi(sum, timeline = listOf(Item.UserMsg("u1", "run tests"), quiet))) }
        rule.onNodeWithText("No files changed", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Tests passed", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("turn-summary").assertHasNoClickAction()
    }

    @Test fun stoppedTurnSaysSo() {
        rule.setContent { ChatTab(SessionUi(sum, timeline = listOf(Item.UserMsg("u1", "x"), card.copy(stopReason = "cancelled", testsPassed = null)))) }
        rule.onNodeWithText("Stopped").assertIsDisplayed()
    }
}
