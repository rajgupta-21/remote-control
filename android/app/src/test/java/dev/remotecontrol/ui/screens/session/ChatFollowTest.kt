package dev.remotecontrol.ui.screens.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Opening a session shows its latest output, not the start of the conversation. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ChatFollowTest {
    @get:Rule val rule = createComposeRule()

    private val sum = SessionSummary(
        id = "s1", title = "t", cwd = "/p", project = "p", cli = "claude", askBefore = AskBefore.risky, state = SessionState.done, createdAt = "x", updatedAt = "x",
    )
    private fun msgs(n: Int) = (0 until n).map { Item.AgentText.of("a$it", "message number $it", false) }

    @Test fun opensAtTheLatestMessage() {
        rule.smallPhone { ChatTab(SessionUi(sum, timeline = msgs(80))) }
        rule.onNodeWithText("message number 79").assertIsDisplayed()
    }

    @Test fun historyArrivingInABurstStillEndsAtTheLatest() {
        var ui by mutableStateOf(SessionUi(sum, timeline = msgs(30)))
        rule.smallPhone { ChatTab(ui) }
        rule.waitForIdle()
        ui = SessionUi(sum, timeline = msgs(200))
        rule.onNodeWithText("message number 199").assertIsDisplayed()
    }

    @Test fun aLongFinalMessageIsShownFromItsEnd() {
        val long = (1..80).joinToString("\n\n") { "paragraph $it" } + "\n\nTHE END"
        rule.smallPhone { ChatTab(SessionUi(sum, timeline = msgs(5) + Item.AgentText.of("last", long, false))) }
        rule.onNodeWithText("THE END").assertIsDisplayed()
    }
}
