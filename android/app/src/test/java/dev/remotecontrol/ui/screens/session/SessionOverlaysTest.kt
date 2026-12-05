package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.model.PermOption
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class SessionOverlaysTest {
    @get:Rule val rule = createComposeRule()

    private val state = AppState(sessions = mapOf("o1" to SessionUi(
        SessionSummary(id = "o1", title = "t", cwd = "/p/x", project = "x", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:58:00Z"),
        changes = listOf(ChangeFile("src/lib/cart.ts", "M", 2, 1, true)),
    )))

    @Test fun tappingAChangedFileOpensTheDiff() {
        rule.smallPhone { SessionScreen(state, "o1", onBack = {}) }
        rule.onNodeWithText("Changes", substring = true).performClick()
        rule.onNodeWithText("cart.ts").performClick()
        rule.onNodeWithText("Mark reviewed").assertIsDisplayed()
    }

    @Test fun anApprovalArrivingWhileReadingADiffIsShown() {
        val opts = listOf(PermOption("allow", "Allow", "allow_once"), PermOption("reject", "Deny", "reject_once"))
        val u = state.sessions.getValue("o1")
        val pending = state.copy(sessions = mapOf("o1" to u.copy(pending = listOf(PermissionRequest("r1", "t1", "npm test", "execute", "npm test", opts)))))
        var st by androidx.compose.runtime.mutableStateOf(state)
        rule.smallPhone { SessionScreen(st, "o1", onBack = {}) }
        rule.onNodeWithText("Changes", substring = true).performClick()
        rule.onNodeWithText("cart.ts").performClick()
        st = pending
        rule.onNodeWithText("Allow").assertIsDisplayed()
        rule.onNodeWithText("Mark reviewed").assertDoesNotExist()
    }
}
