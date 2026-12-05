package dev.remotecontrol.ui.screens.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.AttachmentPreview
import dev.remotecontrol.ui.components.ChatComposer
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ChatTest {
    @get:Rule val rule = createComposeRule()

    private val sum = SessionSummary(
        id = "s1", title = "Fix checkout total rounding", cwd = "/p/storefront", project = "storefront", branch = "feat/checkout",
        cli = "claude", askBefore = AskBefore.risky, state = SessionState.working, createdAt = "x", updatedAt = "x",
    )

    @Test fun subtitleNamesProjectBranchAndTool() {
        assertEquals("storefront · feat/checkout · Claude Code", sessionSubtitle(sum, listOf(CliInfo("claude", "Claude Code", true))))
        assertEquals("storefront · kiro-cli", sessionSubtitle(sum.copy(branch = null, cli = "kiro"), emptyList()))
    }

    @Test fun sendWorksWhileTheAgentIsWorkingSoMessagesQueue() {
        var sent = 0
        rule.smallPhone {
            ChatComposer(value = "also fix tax", onValueChange = {}, placeholder = "Queue a follow-up…", sendEnabled = true, onSend = { sent++ },
                attachments = emptyList(), onRemoveAttachment = {}, onAttach = {})
        }
        rule.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
        assertEquals(1, sent)
    }

    @Test fun attachmentChipsShowAndCanBeRemoved() {
        val atts = mutableStateListOf(AttachmentPreview("checkout.png", image = true), AttachmentPreview("src/lib/cart.ts", image = false), AttachmentPreview("b.png", image = true))
        rule.smallPhone {
            ChatComposer(value = "", onValueChange = {}, placeholder = "Reply", sendEnabled = false, onSend = {},
                attachments = atts, onRemoveAttachment = { atts.removeAt(it) }, onAttach = {})
        }
        rule.onNodeWithText("src/lib/cart.ts").assertIsDisplayed()
        rule.onNodeWithContentDescription("Remove checkout.png").performClick()
        assertEquals(2, atts.size)
    }

    @Test fun queuedFollowUpIsShownInTheChat() {
        val ui = SessionUi(sum, timeline = listOf(Item.UserMsg("u1", "fix it"), Item.Queued("q2", "also fix tax")))
        rule.smallPhone { ChatTab(ui) }
        rule.onNodeWithText("also fix tax").assertIsDisplayed()
        rule.onNodeWithText("Queued · sends after this turn").assertIsDisplayed()
    }

    @Test fun toolLineExpandsToShowOutput() {
        var open by mutableStateOf(false)
        val tool = Item.Tool("t1", "execute", "npm test", "completed", output = "PASS cart.test.ts")
        rule.smallPhone { ChatTab(SessionUi(sum, timeline = listOf(tool))) }
        rule.onNodeWithText("npm test").performClick()
        rule.onNodeWithText("PASS cart.test.ts").assertIsDisplayed()
        open = true
    }
}
