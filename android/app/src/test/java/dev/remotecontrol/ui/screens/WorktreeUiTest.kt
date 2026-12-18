package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.WorktreeInfo
import dev.remotecontrol.model.KeptWorktree
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class WorktreeUiTest {
    @get:Rule val rule = createComposeRule()
    private val clis = listOf(CliInfo("claude", "Claude Code", installed = true, loggedIn = true))
    private val wt = WorktreeInfo("/p/.rc-worktrees/shop-fix", "/p/.rc-worktrees/shop-fix", "rc/fix", "main", "/p/shop")

    @Test fun summaryParsesWorktree() {
        val s = Json { ignoreUnknownKeys = true }.decodeFromString(SessionSummary.serializer(),
            """{"id":"a","title":"t","cwd":"/c","project":"shop","cli":"claude","state":"idle","createdAt":"x","updatedAt":"x","worktree":{"path":"/w","cwd":"/w","branch":"rc/fix","base":"main","repo":"/p/shop"}}""")
        assertEquals("rc/fix", s.worktree?.branch)
    }

    @Test fun worktreeToggleIsSentOnStart() {
        var sent: NewSessionArgs? = null
        rule.smallPhone {
            NewSessionSheet("/p/shop", clis, "claude", AskBefore.risky, onDismiss = {}, onBrowse = {}, onStarted = {},
                start = { sent = it; "id1" })
        }
        rule.onNodeWithTag("worktree-switch").performScrollTo().performClick()
        rule.onNodeWithTag("start-session").performClick()
        rule.waitUntil(3000) { sent != null }
        assertEquals(true, sent!!.worktree)
        assertEquals("/p/shop", sent!!.cwd)
    }

    @Test fun endSheetOffersThreeChoicesAndSendsPick() {
        var picked: String? = null
        rule.smallPhone { EndSessionSheet(wt, onPick = { picked = it }, onDismiss = {}) }
        rule.onNodeWithText("Keep worktree").assertIsDisplayed()
        rule.onNodeWithText("Delete worktree").assertIsDisplayed()
        rule.onNodeWithText("Merge into main").performClick()
        assertEquals("merge", picked)
    }

    @Test fun sessionsHasWorktreesSegment() {
        val s = SessionSummary("a", "Fix cart", "/w", "shop", cli = "claude", state = SessionState.idle, createdAt = "x", updatedAt = "x", worktree = wt)
        val plain = SessionSummary("b", "Plain one", "/p/shop", "shop", cli = "claude", state = SessionState.idle, createdAt = "x", updatedAt = "x")
        rule.smallPhone { SessionsScreen(AppState(sessions = mapOf("a" to SessionUi(s), "b" to SessionUi(plain))), onOpen = {}, onNew = {}, onNavigate = {}) }
        rule.onNodeWithTag("filter-Worktrees").performClick()
        rule.onNodeWithText("Fix cart").assertIsDisplayed()
        rule.onNodeWithText("rc/fix · from main", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Plain one").assertDoesNotExist()
    }

    @Test fun keptWorktreesFromTheComputerCanBeFinishedWithoutTheirSession() {
        val calls = mutableListOf<Pair<String, String>>()
        val src = object : WorktreeSource {
            var kept = listOf(KeptWorktree("/p/.rc-worktrees/shop-old", "/p/.rc-worktrees/shop-old", "rc/old", "main", "/p/shop", "Old cart work"))
            override suspend fun list() = kept
            override suspend fun finish(path: String, action: String) { calls += path to action; kept = emptyList() }
        }
        rule.smallPhone { SessionsScreen(AppState(), onOpen = {}, onNew = {}, onNavigate = {}, worktrees = src) }
        rule.onNodeWithText("Worktrees").performClick()
        rule.waitUntil(3000) { rule.onAllNodesWithText("Old cart work").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Old cart work").performClick()
        rule.onNodeWithText("Delete worktree").performClick()
        rule.waitUntil(3000) { calls.isNotEmpty() }
        assertEquals(listOf("/p/.rc-worktrees/shop-old" to "delete"), calls)
        rule.waitUntil(3000) { rule.onAllNodesWithText("Old cart work").fetchSemanticsNodes().isEmpty() }
    }
}
