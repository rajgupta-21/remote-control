package dev.remotecontrol.ui.screens.session.git

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.RepoFile
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class GitStatusTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun stagingAFileCallsStageAndReloads() {
        val g = FakeGit()
        rule.smallPhone { GitTab(java.util.UUID.randomUUID().toString(), "Claude", onOpenDiff = {}, onAsk = {}, source = g) }
        waitFor("Staged · 1")
        rule.onNodeWithText("Changes · 1").assertIsDisplayed()
        rule.onNodeWithContentDescription("Stage page.tsx").performScrollTo().performClick()
        rule.waitUntil(5_000) { g.calls.count { it == "status" } >= 2 }
        assertTrue("stage [src/app/page.tsx]" in g.calls)
    }

    @Test fun writeWithTheAgentFillsTheMessageAndCommitSendsIt() {
        val g = FakeGit()
        rule.smallPhone(fontScale = 1.3f) { GitTab(java.util.UUID.randomUUID().toString(), "Claude", onOpenDiff = {}, onAsk = {}, source = g) }
        waitFor("Write with Claude")
        rule.onNodeWithText("Write with Claude").performClick()
        waitFor("integer cents")
        rule.onNodeWithText("Commit").assertIsDisplayed().performClick()
        rule.waitUntil(5_000) { g.calls.any { it.startsWith("commit ") } }
        assertEquals("commit fix(cart): compute totals in integer cents false false", g.calls.first { it.startsWith("commit ") })
    }

    @Test fun commitIsDisabledWithNothingStaged() {
        val g = FakeGit(RepoStatus(branch = "main", hasRemote = true, files = listOf(RepoFile("a.txt", "M", false, 1, 0))))
        rule.smallPhone { GitTab(java.util.UUID.randomUUID().toString(), "Claude", onOpenDiff = {}, onAsk = {}, source = g) }
        waitFor("Changes · 1")
        rule.onNodeWithTag("commit-message").performTextInput("msg")
        rule.onNodeWithText("Commit").assertIsNotEnabled()
    }

    @Test fun withoutARemoteThereIsNoPushAndTheHeaderSaysSo() {
        val g = FakeGit(RepoStatus(branch = "main", hasRemote = false, hasCommits = false))
        rule.smallPhone { GitTab(java.util.UUID.randomUUID().toString(), "Claude", onOpenDiff = {}, onAsk = {}, source = g) }
        waitFor("no remote")
        assertTrue(rule.onAllNodesWithText("Push", substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun fixTheMessageSurvivesLeavingTheTab() {
        val g = FakeGit()
        var shown by mutableStateOf(true)
        rule.smallPhone { if (shown) GitTab("s-keep", "Claude", onOpenDiff = {}, onAsk = {}, source = g) }
        waitFor("Staged · 1")
        rule.onNodeWithTag("commit-message").performTextInput("half-written message")
        shown = false
        rule.waitForIdle()
        shown = true
        waitFor("half-written message")
    }
}
