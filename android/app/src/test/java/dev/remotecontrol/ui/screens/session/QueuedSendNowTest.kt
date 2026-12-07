package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class QueuedSendNowTest {
    @get:Rule val rule = createComposeRule()
    private val ui = SessionUi(
        SessionSummary(id = "s1", title = "t", cwd = "/p", project = "p", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "x", updatedAt = "x"),
        timeline = listOf(Item.UserMsg("u1", "fix it"), Item.Queued("q2", "also add tests", queueId = "q7")),
    )

    @Test fun sendNowIsAPlainTextButtonThatSendsThatMessage() {
        var sent: String? = null
        rule.smallPhone { ChatTab(ui, sendNow = { sent = it }) }
        rule.onNodeWithText("Send now").assertIsDisplayed().performClick()
        assertEquals("q7", sent)
        rule.onNodeWithText("Stopping current turn…").assertIsDisplayed()
    }

    @Test fun noSendNowOnOlderDaemon() {
        rule.smallPhone { ChatTab(ui) }
        rule.onAllNodesWithText("Send now").assertCountEquals(0)
    }
}
