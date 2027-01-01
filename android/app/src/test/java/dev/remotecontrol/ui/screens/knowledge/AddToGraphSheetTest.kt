package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.KCommitReply
import dev.remotecontrol.model.KEdge
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KProposal
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KStep
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import dev.remotecontrol.ui.screens.session.SessionScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class AddToGraphSheetTest {
    @get:Rule val rule = createComposeRule()

    @Before fun reset() = KnowledgeCache.clear()

    private val fresh = listOf(
        KNode("chat:p1", KType.CHAT, "Pairing over tunnel"), KNode("topic:tunnel", KType.TOPIC, "Cloudflare tunnel"), KNode("decision:d9", KType.DECISION, "Never restart rc"),
    )
    private val updated = FakeKnowledge.SAMPLE.nodes.first { it.id == "topic:fg" }
    private val proposal = KProposal(
        fresh + updated,
        listOf(KEdge("chat:p1", "topic:tunnel", "about"), KEdge("chat:p1", "decision:d9", "decided"), KEdge("chat:p1", "topic:fg", "related")),
        newNodes = 3, newEdges = 3, updatedNodes = 1,
    )
    private val running = KJob(steps = listOf(KStep("Read 42 messages", "done"), KStep("Parsed 2 code files (AST)", "running")))
    private val ready = KJob(
        "ready",
        listOf(KStep("Read 42 messages", "done"), KStep("Parsed 2 code files (AST)", "done"), KStep("Found 3 ideas", "done"), KStep("Linking to your 6 existing notes", "done")),
        proposal,
    )

    private fun waitForTag(tag: String) = rule.waitUntil(3_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    /** [background] runs the after-close discard inline so the test can see it. */
    private fun sheet(src: FakeKnowledge, added: MutableList<KCommitReply> = mutableListOf(), open: () -> Boolean = { true }) = rule.smallPhone {
        if (open()) AddToGraphSheet("s1", onDismiss = {}, onAdded = { added += it }, source = src, pollMs = 20, background = { b -> kotlinx.coroutines.runBlocking { b() } })
    }

    @Test fun stepsShowLiveThenTheProposal() {
        val src = FakeKnowledge().apply { jobs = mutableListOf(running) } // keeps answering "running"
        sheet(src)
        waitForText("Parsed 2 code files (AST)…")
        rule.onNodeWithText("Read 42 messages").assertIsDisplayed()
        rule.onNodeWithTag("kjob-add").assertIsNotEnabled()
        rule.waitUntil(3_000) { src.calls.count { it == "job:j1" } >= 2 }
        src.jobs = mutableListOf(ready)
        waitForTag("kjob-counts")
        rule.onNodeWithText("3 new notes · 3 new links · 1 note updated").assertIsDisplayed()
        rule.onNodeWithText("Linking to your 6 existing notes").assertIsDisplayed()
        rule.onNodeWithTag("kjob-preview", useUnmergedTree = true).assertExists()
        // chips for the new notes only
        rule.onNodeWithText("Pairing over tunnel").assertExists()
        rule.onNodeWithText("Cloudflare tunnel").assertExists()
        rule.onNodeWithText("Foreground services").assertDoesNotExist()
        assertEquals("add:s1", src.calls.first { it.startsWith("add") })
        assertTrue("polled more than once", src.calls.count { it == "job:j1" } >= 3)
    }

    @Test fun addToGraphCommits() {
        val src = FakeKnowledge().apply { jobs = mutableListOf(ready) }
        val added = mutableListOf<KCommitReply>()
        sheet(src, added)
        waitForTag("kjob-counts")
        rule.onNodeWithTag("kjob-add").assertIsEnabled().performClick()
        rule.waitUntil(3_000) { added.isNotEmpty() }
        assertEquals(KCommitReply(2, 3, 1), added.single())
        assertTrue("commit:j1" in src.calls)
    }

    @Test fun reviewFirstListsEveryNoteAndLink() {
        val src = FakeKnowledge().apply { jobs = mutableListOf(ready) }
        sheet(src)
        waitForTag("kjob-counts")
        rule.onNodeWithTag("kjob-review").performClick()
        waitForTag("kjob-list")
        rule.onNodeWithText("Foreground services").assertExists() // the updated one shows in the full list
        rule.onNodeWithText("Topic · updated").assertExists()
        rule.onNodeWithText("Pairing over tunnel — decided — Never restart rc").assertExists()
    }

    @Test fun closingBeforeAddingDiscards() {
        val src = FakeKnowledge().apply { jobs = mutableListOf(ready) }
        var open by mutableStateOf(true)
        sheet(src, open = { open })
        waitForTag("kjob-counts")
        open = false
        rule.waitForIdle()
        assertTrue(src.calls.toString(), "discard:j1" in src.calls)
    }

    @Test fun closingAfterAddingKeepsIt() {
        val src = FakeKnowledge().apply { jobs = mutableListOf(ready) }
        var open by mutableStateOf(true)
        val added = mutableListOf<KCommitReply>()
        sheet(src, added, open = { open })
        waitForTag("kjob-counts")
        rule.onNodeWithTag("kjob-add").performClick()
        rule.waitUntil(3_000) { added.isNotEmpty() }
        open = false
        rule.waitForIdle()
        assertTrue(src.calls.none { it.startsWith("discard") })
    }

    @Test fun refusedShowsTheReasonAndRetries() {
        val src = FakeKnowledge().apply { addError = RcException("bad_request", "Turn on the knowledge graph in Settings first"); jobs = mutableListOf(ready) }
        sheet(src)
        waitForText("Couldn't read the chat. Turn on the knowledge graph in Settings first.")
        src.addError = null
        rule.onNodeWithTag("kjob-retry").performClick()
        waitForTag("kjob-counts")
    }

    @Test fun failedJobShowsItsError() {
        val src = FakeKnowledge().apply { jobs = mutableListOf(KJob("failed", listOf(KStep("Read 0 messages", "failed")), error = "Session not found")) }
        sheet(src)
        waitForText("Session not found")
        rule.onNodeWithText("Try again").assertIsDisplayed()
    }

    // ---- the session top bar button ----

    private val session = SessionSummary(id = "s1", title = "Pairing", cwd = "/p/rc", project = "rc", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:58:00Z")
    private fun appState(features: List<String>) = AppState(conn = Conn.Online(5), machine = Machine("m", "mac", features = features), sessions = mapOf("s1" to SessionUi(session)))

    @Test fun sessionTopBarOffersAddToGraphOnlyWhenOn() {
        val src = FakeKnowledge(KSettings(enabled = true)).apply { jobs = mutableListOf(ready) }
        rule.smallPhone { SessionScreen(appState(listOf(Feature.KNOWLEDGE)), "s1", onBack = {}, knowledge = src) }
        waitForTag("add-to-graph")
        rule.onNodeWithTag("add-to-graph").performClick()
        waitForText("Add this chat to your knowledge")
        waitForTag("kjob-counts")
    }

    @Test fun sessionTopBarHidesAddToGraphWhenOffOrOld() {
        val off = FakeKnowledge(KSettings(enabled = false))
        var st by mutableStateOf(appState(listOf(Feature.KNOWLEDGE)))
        rule.smallPhone { SessionScreen(st, "s1", onBack = {}, knowledge = off) }
        rule.waitUntil(3_000) { "settings" in off.calls }
        rule.waitForIdle()
        rule.onNodeWithTag("add-to-graph").assertDoesNotExist()
        st = appState(emptyList()) // an older computer: never asks
        rule.waitForIdle()
        rule.onNodeWithTag("add-to-graph").assertDoesNotExist()
    }
}
