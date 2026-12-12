package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.NoteDoc
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Leaving the editor: Back is free when nothing changed, and asks before throwing edits away. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class NoteEditorScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val done = mutableListOf<String?>()
    private val src = FakeKnowledge().apply { noteDoc = NoteDoc("written:rc/Setup.md", "Setup", "rc", "Hello", 1, "h") }

    private fun show(id: String?, title: String? = null) = rule.smallPhone {
        NoteEditorScreen(AppState(conn = Conn.Online(5)), "rc", id, title, onDone = { done += it }, source = src)
    }
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun waitForCall(prefix: String) = rule.waitUntil(3_000) { src.calls.any { it.startsWith(prefix) } }

    @Test fun backWithNothingChangedLeavesAtOnce() {
        show("written:rc/Setup.md")
        waitForCall("readNote")
        rule.waitForIdle()
        back()
        assertEquals(listOf<String?>(null), done)
    }

    @Test fun backWithEditsAsksFirst() {
        show(null, "Idea")
        rule.onNodeWithTag("note-body").performTextInput("draft")
        back()
        rule.onNodeWithText("Discard changes?").assertIsDisplayed()
        assertEquals(emptyList<String?>(), done)
        rule.onNodeWithTag("note-keep-editing").performClick()
        rule.onAllNodesWithTag("note-discard").assertCountEquals(0)
        assertEquals(emptyList<String?>(), done)
        back()
        rule.onNodeWithTag("note-discard").performClick()
        assertEquals(listOf<String?>(null), done)
    }

    @Test fun anExistingNotesTitleIsReadOnly() {
        show("written:rc/Setup.md")
        waitForCall("readNote")
        rule.waitForIdle()
        runCatching { rule.onNodeWithTag("note-title").performTextInput("XYZ") } // a read-only field may refuse input outright
        rule.waitForIdle()
        rule.onNodeWithText("Setup").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("XYZ", substring = true).fetchSemanticsNodes().size)
    }
}
