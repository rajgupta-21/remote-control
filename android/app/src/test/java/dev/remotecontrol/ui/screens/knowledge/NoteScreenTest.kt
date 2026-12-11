package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class NoteScreenTest {
    @get:Rule val rule = createComposeRule()
    private val g = FakeKnowledge.SAMPLE
    private fun node(id: String) = g.nodes.first { it.id == id }

    private val chats = mutableListOf<String>()
    private val files = mutableListOf<Pair<String, String>>()
    private val designs = mutableListOf<String>()
    private val asks = mutableListOf<Pair<String, String>>()
    private val actions = NoteActions(
        openChat = { chats += it.id }, openFile = { n, s -> files += n.id to s }, openDesign = { designs += it.id }, ask = { n, p -> asks += n.id to p },
    )
    private val opened = mutableListOf<String>()
    private val everything = mutableListOf<String>()

    private fun show(start: String, state: AppState = AppState(conn = Conn.Online(5))) = rule.smallPhone {
        var id by remember { mutableStateOf(start) }
        NoteScreen(g, node(id), state, actions, onBack = {}, onOpenNote = { opened += it; id = it }, onEverything = { everything += it })
    }

    @Test fun chatNoteShowsSummaryGroupsAndActions() {
        show("chat:s1")
        rule.onNodeWithTag("note-title").assertIsDisplayed()
        rule.onNodeWithText("Fix LiveService crash").assertIsDisplayed()
        rule.onNodeWithText("CHAT · DEC 10 · RC", substring = true).assertIsDisplayed()
        rule.onNodeWithText("The app crashed with Foreground services timing out. Fixed by Stop by sending count 0.").assertIsDisplayed()
        rule.onNodeWithText("DECISIONS MADE HERE").assertExists()
        rule.onNodeWithText("CODE IT TOUCHED").assertExists()
        rule.onNodeWithText("TOPICS").assertExists()
        rule.onNodeWithText("Open chat").performClick()
        assertEquals(listOf("chat:s1"), chats)
        rule.onNodeWithText("Ask about this").performClick()
        val (id, prompt) = asks.single()
        assertEquals("chat:s1", id)
        assertTrue(prompt, prompt.startsWith("About \"Fix LiveService crash\" (chat) from my knowledge graph."))
        assertTrue(prompt, prompt.contains("LiveService.kt (code)") && prompt.contains("Stop by sending count 0 (decision)"))
    }

    @Test fun tappingAConnectionOpensThatNote() {
        show("chat:s1")
        rule.onNodeWithTag("note-link-decision:d1").performScrollTo()
        rule.onNodeWithTag("note-link-decision:d1").performClick()
        assertEquals(listOf("decision:d1"), opened)
        rule.onNodeWithText("Stop by sending count 0").assertIsDisplayed()
        rule.onNodeWithText("DECISIONS").assertDoesNotExist()
        rule.onNodeWithText("CHATS").assertExists()
    }

    @Test fun tappingAWikiLinkOpensThatNote() {
        // not linked by an edge, so the only "Foreground services" on screen is the [[link]] in the summary
        val g2 = g.copy(edges = g.edges.filterNot { it.from == "chat:s1" && it.to == "topic:fg" })
        rule.smallPhone { NoteScreen(g2, g2.nodes.first { it.id == "chat:s1" }, AppState(), actions, {}, { opened += it }, {}) }
        // tap on the link's words inside the summary
        val summary = rule.onNodeWithTag("note-summary")
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        summary.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.single().layoutInput.text.text
        val box = layouts.single().getBoundingBox(text.indexOf("Foreground services") + 3)
        summary.performTouchInput { click(box.center) }
        assertEquals(listOf("topic:fg"), opened)
    }

    @Test fun backlinksAreListedUnderLinkedFrom() {
        // the decision isn't linked to anything but the chat names it in its summary
        val lone = g.copy(edges = g.edges.filterNot { it.to == "decision:d1" })
        rule.smallPhone { NoteScreen(lone, lone.nodes.first { it.id == "decision:d1" }, AppState(), actions, {}, { opened += it }, {}) }
        rule.onNodeWithText("LINKED FROM").assertExists()
        rule.onNodeWithTag("note-link-chat:s1").performScrollTo().performClick()
        assertEquals(listOf("chat:s1"), opened)
    }

    @Test fun codeNoteOpensTheFileOnlyWhenASessionWorksThere() {
        show("code:/p/rc/Live.kt")
        rule.onNodeWithText("Open file").assertDoesNotExist()
        rule.onNodeWithText("Ask about this").assertIsDisplayed()
    }

    @Test fun codeNoteWithALiveSessionOpensFiles() {
        val s = SessionSummary(id = "live1", title = "t", cwd = "/p/rc", project = "rc", cli = "claude", askBefore = AskBefore.risky, state = SessionState.idle, createdAt = "2026-12-04T11:00:00Z", updatedAt = "2026-12-04T11:58:00Z")
        show("code:/p/rc/Live.kt", AppState(conn = Conn.Online(5), sessions = mapOf("live1" to SessionUi(s))))
        rule.onNodeWithText("/p/rc/app/LiveService.kt").assertExists()
        rule.onNodeWithText("Open file").performClick()
        assertEquals(listOf("code:/p/rc/Live.kt" to "live1"), files)
    }

    @Test fun designNoteOpensTheDesign() {
        show("design:/p/shop#a1")
        rule.onNodeWithText("Open design").performClick()
        assertEquals(listOf("design:/p/shop#a1"), designs)
    }

    @Test fun everythingGoesBackToTheWholeGraph() {
        show("chat:s1")
        rule.onNodeWithText("Everything").performClick()
        assertEquals(listOf("chat:s1"), everything)
    }

    @Test fun primaryActionRules() {
        val st = AppState()
        assertEquals("Open chat", primaryAction(st, node("chat:s1")))
        assertEquals(null, primaryAction(st, node("chat:s1").copy(sessionId = null)))
        assertEquals("Open design", primaryAction(st, node("design:/p/shop#a1")))
        assertEquals(null, primaryAction(st, node("topic:fg")))
        assertEquals(null, primaryAction(st, KNode("code:x", "code", "x", path = "/x")))
    }
}
