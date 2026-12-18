package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Session = Chat · Changes · Files; Preview, Terminal and the full repository open on top from the header. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class SessionToolsTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val ui = SessionUi(
        SessionSummary(id = "o1", title = "Fix preview", cwd = "/p/x", project = "x", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:58:00Z"),
        changes = listOf(ChangeFile("src/lib/cart.ts", "M", 2, 1, true)),
    )
    private val state = AppState(sessions = mapOf("o1" to ui))

    @Test fun threeTabs() = assertEquals(listOf("chat", "changes", "files"), sessionTabs(ui).map { it.id })

    @Test fun routeTabMapsOldKeys() {
        assertEquals("chat" to SessionTool.Preview, routeTab("preview"))
        assertEquals("chat" to SessionTool.Terminal, routeTab("terminal"))
        assertEquals("changes" to SessionTool.Repository, routeTab("git"))
        assertEquals("files" to null, routeTab("files"))
        assertEquals("chat" to null, routeTab("agents"))
    }

    @Test fun headerButtonOpensTerminalAndBackReturnsToTheTab() {
        rule.smallPhone { SessionScreen(state, "o1", onBack = {}) }
        rule.onNodeWithTag("open-terminal").performClick()
        rule.onNodeWithTag("tool-terminal").assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithTag("tool-terminal").assertDoesNotExist()
        rule.onNodeWithText("Chat").assertIsDisplayed()
    }

    @Test fun changesShowTheBranchRowThatOpensTheRepository() {
        var opened = 0
        rule.smallPhone { ChangesTab(ui, onAsk = {}, onOpenRepository = { opened++ }, loadStatus = { RepoStatus(branch = "main", upstream = "origin/main", ahead = 2, hasRemote = true) }) }
        rule.onNodeWithText("main").assertIsDisplayed()
        rule.onNodeWithText("2 ahead · 0 behind origin").assertIsDisplayed()
        rule.onNodeWithTag("repo-row").performClick()
        assertEquals(1, opened)
    }
}
