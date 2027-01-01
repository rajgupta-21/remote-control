package dev.remotecontrol.knowledge

import dev.remotecontrol.net.errorText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.remotecontrol.model.KGraph
import kotlinx.coroutines.CancellationException

sealed interface SaveResult {
    /** [conflict]: the computer's copy changed too; it was moved to the trash folder. */
    data class Saved(val id: String, val conflict: Boolean) : SaveResult
    data class Error(val message: String) : SaveResult
}

/**
 * What the note editor holds: title, Markdown body and cursor, plus load / save / draft against [source].
 * No views in here, so it tests on the JVM. [graph] (the cached one) feeds the `[[` suggestions.
 */
class NoteEditorState(
    private val source: KnowledgeSource,
    val project: String,
    id: String?,
    initialTitle: String = "",
) {
    var title by mutableStateOf(initialTitle)
    var body by mutableStateOf("")
    var cursor by mutableStateOf(0)
    var graph: KGraph? = null
    /** True while a load, save or draft is running. */
    var busy by mutableStateOf(false)
        private set
    /** A load or draft failure to show the user. */
    var message by mutableStateOf<String?>(null)

    var id: String? = id
        private set
    /** An existing note keeps its title here: renaming is its own action (it updates links in other notes). */
    val titleEditable: Boolean get() = id == null
    private var savedTitle = initialTitle
    private var savedBody = ""
    /** True when the title or text differ from what was last loaded or saved. */
    val dirty: Boolean get() = (titleEditable && title != savedTitle) || body != savedBody
    private var baseMtime: Long? = null
    private var baseHash: String? = null
    /** The title the user already agreed to have changed into a file-safe one. */
    private var confirmedTitle: String? = null

    /** Note titles for the open `[[…` at the cursor; empty when the cursor is not inside a link. */
    val suggestions: List<String>
        get() {
            val q = linkQuery(body, cursor) ?: return emptyList()
            return graph?.let { linkSuggestions(it, q, project) } ?: emptyList()
        }

    /** Replaces the open `[[query` with `[[title]]`. */
    fun pick(title: String) {
        if (linkQuery(body, cursor) == null) return
        val (text, at) = insertLink(body, cursor, title)
        body = text; cursor = at
    }

    /** Reads the existing note; a new note has nothing to read. */
    suspend fun load() {
        val noteId = id ?: return
        busy = true
        try {
            val doc = source.readNote(noteId)
            title = doc.title; body = doc.body; cursor = doc.body.length
            savedTitle = doc.title; savedBody = doc.body
            baseMtime = doc.mtime; baseHash = doc.hash
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            message = errorText("Couldn't open the note", e)
        } finally { busy = false }
    }

    suspend fun save(): SaveResult {
        if (!titleEditable) title = savedTitle // never rename on save
        val t = title.trim()
        if (t.isEmpty()) return SaveResult.Error("Give the note a title")
        val safe = safeTitle(t)
        if (titleEditable && safe != t && confirmedTitle != title) {
            confirmedTitle = title
            return SaveResult.Error("Saved as \"$safe\" — some characters can't be in a file name. Save again to confirm.")
        }
        busy = true
        return try {
            val r = source.saveNote(project, t, body, id, baseMtime, baseHash)
            id = r.id; baseMtime = r.mtime; baseHash = r.hash
            savedTitle = title; savedBody = body
            SaveResult.Saved(r.id, r.conflict)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            SaveResult.Error(errorText("Couldn't save the note", e))
        } finally { busy = false }
    }

    /** Asks the AI for a body and puts it in the editor (not on disk: the user saves it). */
    suspend fun draft(prompt: String) {
        busy = true
        try {
            val text = source.draftNote(project, title.trim(), body, prompt)
            body = text; cursor = text.length
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            message = errorText("Couldn't draft the note", e)
        } finally { busy = false }
    }
}
