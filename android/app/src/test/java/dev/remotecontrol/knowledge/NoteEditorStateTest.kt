package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.NoteDoc
import dev.remotecontrol.model.NoteSaveReply
import dev.remotecontrol.ui.screens.knowledge.FakeKnowledge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteEditorStateTest {
    private val doc = NoteDoc("written:rc/Setup.md", "Setup", "rc", "Hello", mtime = 111, hash = "h1")

    @Test fun loadFillsTitleAndBody() = runBlocking {
        val src = FakeKnowledge().apply { noteDoc = doc }
        val s = NoteEditorState(src, "rc", doc.id)
        s.load()
        assertEquals("Setup", s.title)
        assertEquals("Hello", s.body)
        assertEquals(5, s.cursor)
    }

    @Test fun loadOfNewNoteReadsNothing() = runBlocking {
        val src = FakeKnowledge()
        val s = NoteEditorState(src, "rc", null, "Idea")
        s.load()
        assertEquals("Idea", s.title)
        assertFalse(src.calls.any { it.startsWith("readNote") })
    }

    @Test fun saveExistingPassesBaseFromLoad() = runBlocking {
        val src = FakeKnowledge().apply { noteDoc = doc }
        val s = NoteEditorState(src, "rc", doc.id)
        s.load()
        s.body = "Hello there"
        val r = s.save()
        assertEquals(SaveResult.Saved(doc.id, false), r)
        assertEquals(listOf<Any?>("rc", "Setup", "Hello there", doc.id, 111L, "h1"), src.saves.single())
    }

    @Test fun savingAnExistingNoteNeverRenamesIt() = runBlocking {
        val src = FakeKnowledge().apply { noteDoc = doc }
        val s = NoteEditorState(src, "rc", doc.id)
        s.load()
        assertFalse(s.titleEditable)
        s.title = "Something else"
        s.body = "Hello there"
        assertEquals(SaveResult.Saved(doc.id, false), s.save())
        assertEquals(listOf<Any?>("rc", "Setup", "Hello there", doc.id, 111L, "h1"), src.saves.single())
        assertEquals("Setup", s.title)
        assertFalse(s.dirty)
    }

    @Test fun dirtyTracksTitleAndBodyEdits() = runBlocking {
        val src = FakeKnowledge().apply { noteDoc = doc }
        val s = NoteEditorState(src, "rc", doc.id)
        s.load()
        assertFalse(s.dirty)
        s.body = "Hello!"
        assertTrue(s.dirty)
        s.body = "Hello"
        assertFalse(s.dirty)
        val fresh = NoteEditorState(src, "rc", null, "Idea")
        assertTrue(fresh.titleEditable)
        assertFalse(fresh.dirty)
        fresh.title = "Idea 2"
        assertTrue(fresh.dirty)
    }

    @Test fun saveNewHasNoBase() = runBlocking {
        val src = FakeKnowledge()
        val s = NoteEditorState(src, "rc", null)
        s.title = "Idea"; s.body = "text"
        val r = s.save() as SaveResult.Saved
        assertEquals("written:rc/Idea.md", r.id)
        assertEquals(listOf<Any?>("rc", "Idea", "text", null, null, null), src.saves.single())
    }

    @Test fun conflictReplyIsReported() = runBlocking {
        val src = FakeKnowledge().apply { noteDoc = doc; saveReply = NoteSaveReply(doc.id, 222, "h2", conflict = true) }
        val s = NoteEditorState(src, "rc", doc.id)
        s.load()
        assertEquals(SaveResult.Saved(doc.id, true), s.save())
    }

    @Test fun savingAgainUsesTheNewBase() = runBlocking {
        val src = FakeKnowledge().apply { noteDoc = doc; saveReply = NoteSaveReply(doc.id, 222, "h2") }
        val s = NoteEditorState(src, "rc", doc.id)
        s.load(); s.save(); s.save()
        assertEquals(listOf<Any?>("rc", "Setup", "Hello", doc.id, 222L, "h2"), src.saves.last())
    }

    @Test fun blankTitleIsRefused() = runBlocking {
        val src = FakeKnowledge()
        val s = NoteEditorState(src, "rc", null)
        s.title = "   "
        assertEquals(SaveResult.Error("Give the note a title"), s.save())
        assertTrue(src.saves.isEmpty())
    }

    @Test fun draftReplacesBodyWithoutSaving() = runBlocking {
        val src = FakeKnowledge().apply { draftReply = "Hi!" }
        val s = NoteEditorState(src, "rc", null)
        s.title = "Greeting"; s.body = "old"
        s.draft("say hi")
        assertEquals("Hi!", s.body)
        assertEquals(3, s.cursor)
        assertTrue(src.saves.isEmpty())
        assertTrue(src.calls.contains("draftNote:rc/Greeting"))
    }

    @Test fun unsafeTitleWarnsOnceThenSaves() = runBlocking {
        val src = FakeKnowledge()
        val s = NoteEditorState(src, "rc", null)
        s.title = "a/b"
        assertEquals(SaveResult.Error("Saved as \"a-b\" — some characters can't be in a file name. Save again to confirm."), s.save())
        assertTrue(src.saves.isEmpty())
        assertTrue(s.save() is SaveResult.Saved)
        assertEquals(1, src.saves.size)
    }

    @Test fun editingTheTitleAfterTheWarningWarnsAgain() = runBlocking {
        val s = NoteEditorState(FakeKnowledge(), "rc", null)
        s.title = "a/b"; s.save()
        s.title = "a/c"
        assertTrue(s.save() is SaveResult.Error)
    }

    @Test fun suggestionsComeFromTheGraphWhileInsideALink() {
        val g = KGraph(listOf(KNode("written:rc/Dispatchers.md", KType.NOTE, "Dispatchers", project = "rc"), KNode("c:1", KType.CHAT, "Other")))
        val s = NoteEditorState(FakeKnowledge(), "rc", null)
        s.graph = g
        s.body = "uses [[Dis"; s.cursor = s.body.length
        assertEquals(listOf("Dispatchers"), s.suggestions)
        s.body = "uses plain"; s.cursor = s.body.length
        assertEquals(emptyList<String>(), s.suggestions)
    }

    @Test fun pickInsertsTheLink() {
        val s = NoteEditorState(FakeKnowledge(), "rc", null)
        s.body = "uses [[Dis"; s.cursor = s.body.length
        s.pick("Dispatchers")
        assertEquals("uses [[Dispatchers]]", s.body)
        assertEquals(20, s.cursor)
    }
}
