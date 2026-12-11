package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AgentNode
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class AgentViewTest {
    @get:Rule val rule = createComposeRule()

    private val sum = SessionSummary(
        id = "s1", title = "Fix checkout", cwd = "/p/store", project = "store", branch = "main",
        cli = "claude", askBefore = AskBefore.risky, state = SessionState.working, createdAt = "x", updatedAt = "x",
    )
    private val tool = Item.Tool("sa1", "other", "Sub-agent: test-writer", "in_progress", subAgent = "test-writer")
    private val node = AgentNode("sa1", "test-writer", SessionState.working, "Write refresh.spec.ts", startedAt = 1_000)
    private fun ui(tool: Item.Tool = this.tool, node: AgentNode = this.node) =
        SessionUi(sum, timeline = listOf(Item.UserMsg("u1", "write tests"), tool), agents = listOf(node))

    @Test fun elapsedAndStateWords() {
        assertEquals("42s", agentElapsed(node.copy(endedAt = 43_000), 0))
        assertEquals("3m 05s", agentElapsed(node.copy(endedAt = 186_000), 0))
        assertEquals("Working", agentStateLabel(SessionState.working))
        assertEquals("Finished", agentStateLabel(SessionState.done))
        assertEquals("Failed", agentStateLabel(SessionState.error))
    }

    @Test fun subAgentShowsAsACardInTheChatNotAToolLine() {
        rule.smallPhone { ChatTab(ui()) }
        rule.onNodeWithTag("agent-card").assertIsDisplayed()
        rule.onNodeWithTag("agent-card").assertTextContains("test-writer").assertTextContains("Working")
        // The prompt stays out of the chat; it is shown on the agent's own screen.
        rule.onNodeWithTag("agent-card").assert(hasText("Write refresh.spec.ts", substring = true).not())
    }

    @Test fun tappingTheCardOpensThatAgent() {
        var opened: String? = null
        rule.smallPhone { ChatTab(ui(), onOpenAgent = { opened = it }) }
        rule.onNodeWithTag("agent-card").performClick()
        assertEquals("sa1", opened)
    }

    @Test fun ordinaryToolCallsStayAsLines() {
        val plain = Item.Tool("t1", "execute", "npm test", "completed")
        rule.smallPhone { ChatTab(SessionUi(sum, timeline = listOf(plain))) }
        rule.onNodeWithText("npm test").assertIsDisplayed()
        assertFalse(rule.onAllNodesWithTagCount("agent-card") > 0)
    }

    @Test fun agentScreenShowsTaskAndReport() {
        val done = tool.copy(status = "completed", output = "## Result\n\n| File | State |\n|---|---|\n| refresh.spec.ts | Done |")
        rule.smallPhone { AgentScreen(ui(done, node.copy(state = SessionState.done, endedAt = 61_000)), "sa1", onClose = {}) }
        rule.onNodeWithText("Write refresh.spec.ts").assertIsDisplayed()
        rule.onNodeWithText("Result").assertIsDisplayed()
        rule.onNodeWithTag("md-table").assertIsDisplayed()
    }

    @Test fun agentScreenExplainsAWorkingAgentWithNoReportYet() {
        rule.smallPhone { AgentScreen(ui(), "sa1", onClose = {}) }
        rule.onNodeWithText("Still working. Its report appears here as soon as it has something to show.").assertIsDisplayed()
    }

    @Test fun agentScreenForAnUnknownAgentSaysSo() {
        rule.smallPhone { AgentScreen(ui(), "gone", onClose = {}) }
        rule.onNodeWithText("This agent is no longer in the session.").assertIsDisplayed()
    }

    @Test fun sessionTabsNoLongerListAgents() {
        assertFalse(sessionTabs(ui()).any { it.id == "agents" })
    }
}

private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
    onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size
