package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.knowledge.chipTypes
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.Machine
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class KnowledgeScreenTest {
    @get:Rule val rule = createComposeRule()
    private val state = AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE)))

    @Before fun reset() = KnowledgeCache.clear()

    private fun waitForTag(tag: String) = rule.waitUntil(3_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    private fun show(src: FakeKnowledge, st: AppState = state, settings: MutableList<Unit> = mutableListOf(), actions: NoteActions = NoteActions()) = rule.smallPhone {
        KnowledgeScreen(st, onNavigate = {}, onOpenSettings = { settings += Unit }, actions = actions, source = src)
    }

    @Test fun offOffersTurnOn() {
        val opened = mutableListOf<Unit>()
        show(FakeKnowledge(KSettings(enabled = false)), settings = opened)
        waitForTag("knowledge-off")
        rule.onNodeWithText("Turn on").performClick()
        assertEquals(1, opened.size)
        rule.onNodeWithTag("tab-Library").assertIsDisplayed() // the nav shows the tab it is on
    }

    @Test fun graphShowsChipsHintAndControls() {
        val src = FakeKnowledge()
        show(src)
        waitForTag("khint")
        rule.onNodeWithText("6 notes · 5 links · tap a dot").assertIsDisplayed()
        chipTypes(notes = false, repos = false).forEach { rule.onNodeWithTag("kchip-$it").assertExists() }
        rule.onNodeWithText("All projects").assertIsDisplayed()
        rule.onNodeWithText("Everything").assertIsDisplayed()
        rule.onNodeWithText("Around a note").assertIsDisplayed()
        rule.onNodeWithContentDescription("Zoom in").performClick()
        rule.onNodeWithContentDescription("Zoom out").performClick()
        rule.onNodeWithContentDescription("Recenter").performClick()
        rule.onNodeWithContentDescription("Knowledge graph").assertExists()
    }

    // New app + old computer: no `notes` feature means no notes UI at all.
    @Test fun withoutTheNotesFeatureThereIsNoNotesUi() {
        show(FakeKnowledge())
        waitForTag("khint")
        rule.onNodeWithTag("kchip-${KType.NOTE}").assertDoesNotExist()
        rule.onNodeWithTag("knew-note").assertDoesNotExist()
        rule.onNodeWithTag("kscope").performClick()
        rule.onNodeWithTag("knew-project").assertDoesNotExist()
    }

    @Test fun withTheNotesFeatureThereIsAMyNotesChipAndNewNote() {
        val st = AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE, Feature.NOTES)))
        val edits = mutableListOf<Triple<String, String?, String?>>()
        val src = FakeKnowledge().apply { projectList = listOf(dev.remotecontrol.model.NotesProject("Learning", personal = true)) }
        rule.smallPhone { KnowledgeScreen(st, onNavigate = {}, onOpenSettings = {}, source = src, onEditNote = { p, i, t -> edits += Triple(p, i, t) }) }
        waitForTag("khint")
        rule.onNodeWithTag("kchip-${KType.NOTE}").assertExists()
        rule.onNodeWithText("My notes").assertIsDisplayed()
        // scoped to a project: + opens the editor for it straight away
        rule.onNodeWithTag("kscope").performClick()
        rule.onNodeWithText("shop").performClick()
        rule.onNodeWithTag("knew-note").performClick()
        assertEquals(listOf(Triple("shop", null, null)), edits)
    }

    @Test fun withTheCodeMapFeatureTheGraphAsksForReposAndShowsARepoChip() {
        val st = AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE, Feature.CODE_MAP)))
        val src = FakeKnowledge()
        show(src, st)
        waitForTag("khint")
        assertTrue(src.calls.contains("graph+repos"))
        rule.onNodeWithTag("kchip-${KType.REPO}").assertExists()
    }

    @Test fun withoutTheCodeMapFeatureNoReposAreAskedForOrOffered() {
        val src = FakeKnowledge()
        show(src)
        waitForTag("khint")
        assertTrue(src.calls.contains("graph"))
        assertTrue(src.calls.none { it == "graph+repos" })
        rule.onNodeWithTag("kchip-${KType.REPO}").assertDoesNotExist()
    }

    @Test fun newNoteFromAllProjectsAsksWhichProject() {
        val st = AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE, Feature.NOTES)))
        val edits = mutableListOf<String>()
        val src = FakeKnowledge().apply { projectList = listOf(dev.remotecontrol.model.NotesProject("Learning", personal = true)) }
        rule.smallPhone { KnowledgeScreen(st, onNavigate = {}, onOpenSettings = {}, source = src, onEditNote = { p, _, _ -> edits += p }) }
        waitForTag("khint")
        rule.onNodeWithTag("knew-note").performClick()
        rule.onNodeWithText("Which project?").assertIsDisplayed()
        rule.onNodeWithText("Learning").performClick()
        assertEquals(listOf("Learning"), edits)
    }

    @Test fun newPersonalProjectAsksForANameAndCreatesIt() {
        val st = AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE, Feature.NOTES)))
        val src = FakeKnowledge()
        rule.smallPhone { KnowledgeScreen(st, onNavigate = {}, onOpenSettings = {}, source = src) }
        waitForTag("khint")
        rule.onNodeWithTag("kscope").performClick()
        rule.onNodeWithTag("knew-project").performClick()
        rule.onNodeWithTag("kproject-name").performTextInput("Learning")
        rule.onNodeWithTag("kproject-create").performClick()
        rule.waitUntil(3_000) { src.calls.contains("createProject:Learning") }
    }

    @Test fun typeChipFiltersNotes() {
        show(FakeKnowledge())
        waitForTag("khint")
        rule.onNodeWithTag("kchip-${KType.CODE}").performClick()
        rule.onNodeWithText("5 notes · 3 links · tap a dot").assertIsDisplayed()
        rule.onNodeWithTag("kchip-${KType.CODE}").performClick()
        rule.onNodeWithText("6 notes · 5 links · tap a dot").assertIsDisplayed()
    }

    @Test fun projectScopeShowsThatProjectsNotes() {
        show(FakeKnowledge())
        waitForTag("khint")
        rule.onNodeWithTag("kscope").performClick()
        rule.onNodeWithText("shop").performClick()
        rule.onNodeWithText("2 notes · 1 link · tap a dot").assertIsDisplayed()
        rule.onNodeWithTag("kscope").performClick()
        rule.onNodeWithText("All projects").performClick() // the menu item (the pill now says "shop")
        rule.onNodeWithText("6 notes · 5 links · tap a dot").assertIsDisplayed()
    }

    @Test fun aroundANoteShowsTheBestLinkedNeighbourhood() {
        show(FakeKnowledge())
        waitForTag("khint")
        rule.onNodeWithText("Around a note").performClick()
        // the busiest note is the chat about LiveService: it and everything two links out (not the shop notes)
        rule.onNodeWithText("4 notes · 4 links · tap a dot").assertIsDisplayed()
    }

    @Test fun searchSelectsANoteThenPeekOpensTheNote() {
        show(FakeKnowledge())
        waitForTag("khint")
        rule.onNodeWithContentDescription("Search notes").performClick()
        rule.onNodeWithTag("ksearch").performTextInput("live")
        rule.onNodeWithText("LiveService.kt").performClick()
        waitForTag("kpeek")
        rule.onNodeWithText("Code · 2 links").assertIsDisplayed()
        rule.onAllNodesWithTag("khint").fetchSemanticsNodes().let { assertTrue("hint hides while a note is selected", it.isEmpty()) }
        rule.onNodeWithText("Open note").performClick()
        waitForTag("note-title")
        rule.onNodeWithTag("note-title").assertIsDisplayed()
        rule.onNodeWithText("Code it touched").assertDoesNotExist() // that's for chats
        rule.onNodeWithText("Topics".uppercase()).assertExists()
    }

    @Test fun searchWithNoMatchSaysSo() {
        show(FakeKnowledge())
        waitForTag("khint")
        rule.onNodeWithContentDescription("Search notes").performClick()
        rule.onNodeWithTag("ksearch").performTextInput("zebra")
        rule.onNodeWithText("No notes match “zebra”.").assertIsDisplayed()
    }

    @Test fun emptyGraphSaysHowToStart() {
        val opened = mutableListOf<Unit>()
        show(FakeKnowledge(graph = KGraph()), settings = opened)
        waitForTag("knowledge-empty")
        rule.onNodeWithText("Open settings").performClick()
        assertEquals(1, opened.size)
    }

    @Test fun loadErrorRetries() {
        val src = FakeKnowledge().apply { settingsError = RcException("internal", "Disk is full") }
        show(src)
        waitForText("Your computer's disk is full. Free some space, then try again.")
        src.settingsError = null
        rule.onNodeWithText("Try again").performClick()
        waitForTag("khint")
    }

    @Test fun offlineWithNothingCached() {
        show(FakeKnowledge(), st = state.copy(conn = Conn.Unreachable(0, asleepLikely = false)))
        rule.onNodeWithText("Not connected").assertIsDisplayed()
    }

    // ---- the canvas itself ----

    @Test fun tapADotSelectsItTapEmptyClearsDragPans() {
        val view = GraphViewState(FakeKnowledge.SAMPLE)
        val taps = mutableListOf<String?>()
        rule.smallPhone { Box(Modifier.size(320.dp).testTag("g")) { GraphView(view, onTap = { taps += it }) } }
        rule.waitUntil(5_000) { !view.running }
        val p = view.screenOf("chat:s1")!!
        rule.onNodeWithTag("g").performTouchInput { click(Offset(p.x * density, p.y * density)) }
        assertEquals(listOf<String?>("chat:s1"), taps)
        rule.onNodeWithTag("g").performTouchInput { click(Offset(2f, 2f)) }
        assertEquals(listOf("chat:s1", null), taps)
        val before = view.camera.panX
        rule.onNodeWithTag("g").performTouchInput { swipe(Offset(4f, 300f), Offset(200f, 300f)) } // empty space: pans, no tap
        assertNotEquals(before, view.camera.panX)
        assertEquals(2, taps.size)
    }

    @Test fun dragADotMovesItAndWakesTheLayout() {
        val view = GraphViewState(FakeKnowledge.SAMPLE)
        rule.smallPhone { Box(Modifier.size(320.dp).testTag("g")) { GraphView(view) } }
        rule.waitUntil(5_000) { !view.running }
        val i = view.index.getValue("topic:fg")
        val p = view.screenOf("topic:fg")!!
        val wx = view.sim.x[i]
        rule.onNodeWithTag("g").performTouchInput { swipe(Offset(p.x * density, p.y * density), Offset(p.x * density + 120f, p.y * density), durationMillis = 300) }
        assertTrue("dragged dot moved", view.sim.x[i] > wx + 10f)
        assertEquals(-1, view.sim.dragged)
    }

    @Test fun emptyGraphViewDrawsWithoutCrashing() {
        val view = GraphViewState(KGraph())
        rule.smallPhone { Box(Modifier.size(200.dp)) { GraphView(view) } }
        rule.waitForIdle()
        assertNull(view.screenOf("x"))
    }
}
