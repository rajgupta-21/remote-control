package dev.remotecontrol.ui.screens.session.git

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.net.RcException
import dev.remotecontrol.model.LogReply
import dev.remotecontrol.model.RepoStatus
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class GitPanesTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun open(g: FakeGit, tab: String, onAsk: (String) -> Unit = {}, onUrl: (String) -> Unit = {}, onCommit: (String) -> Unit = {}) {
        rule.smallPhone { GitTab(java.util.UUID.randomUUID().toString(), "Claude", onOpenDiff = {}, onAsk = onAsk, onOpenCommit = onCommit, onOpenUrl = onUrl, source = g) }
        waitFor(tab)
        rule.onNodeWithText(tab).performClick()
    }

    @Test fun historyShowsCommitsAndOpensDetail() {
        var opened = ""
        open(FakeGit(), "History", onCommit = { opened = it })
        waitFor("Merge side")
        rule.onNodeWithText("side work").assertIsDisplayed()
        rule.onNodeWithText("Merge side").performClick()
        assertEquals("m".repeat(40), opened)
    }

    @Test fun createPrWithoutGhOpensTheCompareUrl() {
        var url = ""
        val g = FakeGit().apply { prError = RcException("unsupported", "GitHub CLI isn't set up", compareUrl = "https://github.com/o/r/compare/feat/checkout?expand=1") }
        open(g, "History", onUrl = { url = it })
        waitFor("2 commits ahead")
        rule.onNodeWithText("Create PR").performClick()
        rule.waitUntil(5_000) { url.isNotEmpty() }
        assertEquals("https://github.com/o/r/compare/feat/checkout?expand=1", url)
    }

    @Test fun longPressExplainsACommit() {
        var asked = ""
        open(FakeGit(), "History", onAsk = { asked = it })
        waitFor("integer cents")
        rule.onNodeWithText("fix(cart): compute totals in integer cents").performTouchInput { longClick() }
        rule.onNodeWithText("Explain this commit").performClick()
        assertEquals("Explain commit aaaaaaa (fix(cart): compute totals in integer cents): ", asked)
    }

    @Test fun switchingABranchAsksFirst() {
        val g = FakeGit()
        open(g, "Branches")
        waitFor("origin/main")
        rule.onNodeWithText("main").performClick()
        rule.onNodeWithText("Switch to main").performClick()
        rule.waitUntil(5_000) { "switch main" in g.calls }
    }

    @Test fun popAStash() {
        val g = FakeGit()
        open(g, "Stashes")
        waitFor("wip")
        rule.onNodeWithText("Pop").performClick()
        rule.waitUntil(5_000) { "stash pop stash@{0}" in g.calls }
        assertTrue(true)
    }

    @Test fun fixAPageThatRepeatsACommitDoesNotCrash() {
        val g = FakeGit()
        val c = g.commits
        g.pages = mapOf(null to LogReply(c.take(2), next = "2"), "2" to LogReply(c.drop(1)))
        open(g, "History")
        waitFor("Merge side")
        rule.onNodeWithTag("history").performScrollToIndex(3)
        waitFor("init")
        assertEquals(1, rule.onAllNodesWithText("fix(cart): compute totals in integer cents").fetchSemanticsNodes().size)
    }

    @Test fun fixHistoryReloadsAfterARevert() {
        val g = FakeGit()
        open(g, "History")
        waitFor("integer cents")
        rule.onNodeWithText("fix(cart): compute totals in integer cents").performTouchInput { longClick() }
        rule.onNodeWithText("Revert commit").performClick()
        rule.waitUntil(5_000) { g.calls.count { it == "log null" } >= 2 }
    }

    @Test fun fixCreatePrIsOfferedForABranchNeverPushed() {
        open(FakeGit(RepoStatus(branch = "feat/new", hasRemote = true)), "History")
        waitFor("Create PR")
    }

    @Test fun fixNoCreatePrOnTheDefaultBranch() {
        open(FakeGit(RepoStatus(branch = "main", upstream = "origin/main", ahead = 2, hasRemote = true)), "History")
        waitFor("init")
        assertTrue(rule.onAllNodesWithText("Create PR").fetchSemanticsNodes().isEmpty())
    }
}
