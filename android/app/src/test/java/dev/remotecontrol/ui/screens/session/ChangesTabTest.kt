package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.state.ReviewComment
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ChangesTabTest {
    @get:Rule val rule = createComposeRule()

    private fun ui(id: String) = SessionUi(
        SessionSummary(id = id, title = "t", cwd = "/p/x", project = "x", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:58:00Z"),
        changes = listOf(ChangeFile("src/lib/cart.ts", "M", 2, 1, true), ChangeFile("src/app/page.tsx", "A", 5, 0, true)),
    )

    @Test fun tappingAReviewedCircleUpdatesProgress() {
        rule.smallPhone { ChangesTab(ui("c-rev"), onAsk = {}) }
        rule.onNodeWithText("0 of 2 reviewed").assertIsDisplayed()
        rule.onNodeWithContentDescription("Mark cart.ts reviewed").performClick()
        rule.onNodeWithText("1 of 2 reviewed").assertIsDisplayed()
    }

    @Test fun commentsLeftInTheDiffBecomeASendReviewButton() {
        Store.addComment("c-com", ReviewComment("src/lib/cart.ts", 12, "use cents"))
        Store.addComment("c-com", ReviewComment("src/app/page.tsx", 3, "rename"))
        var sent = ""
        rule.smallPhone { ChangesTab(ui("c-com"), onAsk = {}, onSendReview = { sent = it }) }
        rule.onNodeWithText("Send review (2)").performClick()
        assertEquals("Review comments:\n- src/lib/cart.ts:12 — use cents\n- src/app/page.tsx:3 — rename", sent)
    }

    @Test fun commentsStaySendableAndRemovableWhenNoSessionFilesAreLeft() {
        Store.addComment("c-strand", ReviewComment("src/lib/cart.ts", 12, "use cents"))
        Store.addComment("c-strand", ReviewComment("src/lib/cart.ts", 14, "typo"))
        val committed = ui("c-strand").copy(changes = emptyList())
        rule.smallPhone { ChangesTab(committed, onAsk = {}) }
        rule.onNodeWithText("Send review (2)").assertIsDisplayed()
        rule.onNodeWithText("use cents", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("Remove comment on cart.ts:14").performClick()
        rule.onNodeWithText("Send review (1)").assertIsDisplayed()
    }
}
