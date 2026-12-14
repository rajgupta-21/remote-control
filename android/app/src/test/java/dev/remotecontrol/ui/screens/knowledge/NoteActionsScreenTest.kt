package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.KEdge
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.NoteDoc
import dev.remotecontrol.model.NoteRenameReply
import dev.remotecontrol.model.NotesProject
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The Note screen's actions for written notes, ghosts and kept decisions/topics (feature `notes`). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class NoteActionsScreenTest {
    @get:Rule val rule = createComposeRule()

    private val a = KNode("written:rc/Alpha.md", KType.NOTE, "Alpha", "Alpha summary", "rc")
    private val b = KNode("written:rc/Beta.md", KType.NOTE, "Beta", null, "rc")
    private val ghost = KNode("ghost:rc/gamma", KType.NOTE, "Gamma", null, "rc", ghost = true)
    private val topic = KNode("topic:fg", KType.TOPIC, "Foreground services")
    private val g = KGraph(listOf(a, b, ghost, topic), listOf(KEdge(a.id, b.id, "links"), KEdge(a.id, ghost.id, "links")))

    private val edits = mutableListOf<Triple<String, String?, String?>>()
    private val changed = mutableListOf<String?>()
    private val src = FakeKnowledge(graph = g).apply { noteDoc = NoteDoc(a.id, "Alpha", "rc", "Hello **world** see [[Beta]]", 5, "h") }

    private fun show(node: KNode, notesOn: Boolean = true, scope: String? = "rc", projects: List<NotesProject> = emptyList()) = rule.smallPhone {
        NoteScreen(
            g, node, AppState(conn = Conn.Online(5)), NoteActions(), onBack = {}, onOpenNote = {}, onEverything = {},
            notesOn = notesOn, source = src, projects = projects, scopeProject = scope,
            onEdit = { p, id, t -> edits += Triple(p, id, t) }, onChanged = { changed += it },
        )
    }
    private fun waitForTag(tag: String) = rule.waitUntil(3_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun openMenu(item: String) {
        rule.onNodeWithTag("note-more").performClick()
        rule.onNodeWithTag("note-menu-$item").performClick()
    }

    @Test fun frontMatterIsNotShownOnTheNoteScreen() {
        src.noteDoc = NoteDoc(a.id, "Alpha", "rc", "---\ncreated: 2026-12-01T00:00:00.000Z\nupdated: 2026-12-02T00:00:00.000Z\n---\nHello **world**", 5, "h")
        show(a)
        waitForText("Hello")
        rule.onAllNodesWithText("created:", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun writtenNoteShowsItsBodyAndGroups() {
        show(a)
        waitForTag("note-body")
        waitForText("Hello")
        rule.onNodeWithText("NOTES").assertExists()
        rule.onNodeWithTag("note-link-${b.id}").assertExists()
        rule.onNodeWithTag("note-link-${ghost.id}").assertExists()
        assertTrue("readNote:${a.id}" in src.calls)
    }

    @Test fun backlinksShowOnTheLinkedNote() {
        show(b)
        rule.onNodeWithText("BACKLINKS").assertExists()
        rule.onNodeWithTag("note-link-${a.id}").assertExists()
    }

    @Test fun editOpensTheEditorForThatNote() {
        show(a)
        rule.onNodeWithTag("note-action-Edit").performClick()
        assertEquals(listOf(Triple("rc", a.id as String?, null as String?)), edits)
    }

    @Test fun ghostOffersCreateThisWithItsTitle() {
        show(ghost)
        rule.onNodeWithTag("note-ghost").assertIsDisplayed()
        rule.onNodeWithTag("note-action-CreateThis").performClick()
        assertEquals(listOf(Triple("rc", null as String?, "Gamma" as String?)), edits)
        assertTrue(src.calls.none { it.startsWith("readNote") })
    }

    @Test fun deleteNamesTheNoteAndConfirms() {
        show(a)
        openMenu("Delete")
        rule.onNodeWithText("Delete “Alpha”? It moves to the trash folder.").assertIsDisplayed()
        rule.onNodeWithTag("note-delete-cancel").performClick()
        assertTrue(src.calls.none { it.startsWith("deleteNote") })
        openMenu("Delete")
        rule.onNodeWithTag("note-delete-confirm").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        assertTrue("deleteNote:${a.id}" in src.calls)
        assertEquals(listOf<String?>(null), changed)
    }

    @Test fun renameShowsHowManyLinksWereUpdated() {
        src.renameReply = NoteRenameReply(a.id, relinked = 3) // the parent swaps in the renamed note; here the id stays
        show(a)
        openMenu("Rename")
        rule.onNodeWithTag("note-rename-field").performTextClearance()
        rule.onNodeWithTag("note-rename-field").performTextInput("Alpha2")
        rule.onNodeWithTag("note-rename-confirm").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        assertTrue("renameNote:${a.id}:Alpha2" in src.calls)
        assertEquals(listOf<String?>(a.id), changed)
        rule.onNodeWithTag("note-status").assertIsDisplayed()
        rule.onNodeWithText("Renamed. 3 links in other notes now point here.").assertExists()
    }

    @Test fun renameMessageOnlyShowsOnTheRenamedNote() {
        src.renameReply = NoteRenameReply("written:rc/Alpha2.md", relinked = 1)
        show(a)
        openMenu("Rename")
        rule.onNodeWithTag("note-rename-field").performTextClearance()
        rule.onNodeWithTag("note-rename-field").performTextInput("Alpha2")
        rule.onNodeWithTag("note-rename-confirm").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        rule.onNodeWithTag("note-status").assertDoesNotExist() // still showing Alpha, not the renamed note
    }

    @Test fun keepingATopicInTheScopedProjectNeedsNoPicker() {
        show(topic, scope = "rc")
        rule.onNodeWithTag("note-action-KeepAsMine").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        assertEquals(listOf("topic:fg" to "rc"), src.kept)
        assertEquals(listOf<String?>("written:rc/Kept.md"), changed)
    }

    @Test fun keepingATopicFromAllProjectsAsksWhichProject() {
        show(topic, scope = null, projects = listOf(NotesProject("diary", personal = true)))
        rule.onNodeWithTag("note-action-KeepAsMine").performClick()
        rule.onNodeWithText("Keep in which project?").assertIsDisplayed()
        assertTrue(src.kept.isEmpty())
        rule.onNodeWithTag("note-keep-diary").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        assertEquals(listOf("topic:fg" to "diary"), src.kept)
    }

    @Test fun aDecisionWithoutAProjectAsksWhichProject() {
        val dec = KNode("decision:d", KType.DECISION, "Use WAL", null, null)
        show(dec, scope = null, projects = listOf(NotesProject("diary", personal = true)))
        rule.onNodeWithTag("note-action-KeepAsMine").performClick()
        rule.onNodeWithText("Keep in which project?").assertIsDisplayed()
        assertTrue(src.kept.isEmpty())
        rule.onNodeWithTag("note-keep-diary").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        assertEquals(listOf("decision:d" to "diary"), src.kept)
    }

    @Test fun aDecisionWithAProjectNeedsNoPicker() {
        val dec = KNode("decision:d", KType.DECISION, "Use WAL", null, "rc")
        show(dec, scope = null)
        rule.onNodeWithTag("note-action-KeepAsMine").performClick()
        rule.waitUntil(3_000) { changed.isNotEmpty() }
        assertEquals(listOf<Pair<String, String?>>("decision:d" to null), src.kept)
    }

    @Test fun noNoteActionsWithoutTheFeature() {
        show(a, notesOn = false)
        rule.onNodeWithTag("note-action-Edit").assertDoesNotExist()
        rule.onNodeWithTag("note-ask").assertIsDisplayed()
        assertTrue(src.calls.none { it.startsWith("readNote") })
    }
}
