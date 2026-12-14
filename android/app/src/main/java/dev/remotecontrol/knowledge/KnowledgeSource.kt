package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KCommitReply
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KJobId
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KSettingsReply
import dev.remotecontrol.model.NameReply
import dev.remotecontrol.model.NoteDoc
import dev.remotecontrol.model.NoteDraftReply
import dev.remotecontrol.model.NoteIdReply
import dev.remotecontrol.model.NoteRenameReply
import dev.remotecontrol.model.NoteSaveReply
import dev.remotecontrol.model.NotesProject
import dev.remotecontrol.model.NotesProjectsReply
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.state.Store
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject

/** Every knowledge request (feature `knowledge`). Screens take one, so tests can answer from memory. */
interface KnowledgeSource {
    suspend fun settings(): KSettings
    /** [patch]: only the keys to change ([settingsPatch]). Returns the settings now in force. */
    suspend fun setSettings(patch: JsonObject): KSettings
    /** [project] limits to that project's notes plus the topics and decisions linked to them. */
    /** [repos] (feature `codeMap`): also the repos of mapped projects and how they connect. */
    suspend fun graph(project: String? = null, notes: Boolean = false, repos: Boolean = false): KGraph
    /** Starts extracting a live or saved session; returns the job id. [commit] = merge without review. */
    suspend fun addSession(sessionId: String, commit: Boolean = false): String
    suspend fun job(jobId: String): KJob
    suspend fun commit(jobId: String): KCommitReply
    suspend fun discard(jobId: String)
    /** Rebuilds from designs, project notes and recent sessions (auto-commits); returns the job id. */
    suspend fun rebuild(): String
    /** Removes the graph (not the vault files). */
    suspend fun delete()

    // Written notes (feature `notes`).
    suspend fun projects(): List<NotesProject>
    /** Makes a personal project folder; returns its name. */
    suspend fun createProject(name: String): String
    suspend fun readNote(id: String): NoteDoc
    /** Creates the note when [id] is null. [baseMtime] / [baseHash] are from the [readNote] this edit started from. */
    suspend fun saveNote(project: String, title: String, body: String, id: String? = null, baseMtime: Long? = null, baseHash: String? = null): NoteSaveReply
    suspend fun renameNote(id: String, title: String): NoteRenameReply
    /** Moves the note to the vault's trash folder. */
    suspend fun deleteNote(id: String)
    /** Turns an extracted decision or topic into a written note; returns its id. [project] is needed for topics. */
    suspend fun keepNote(nodeId: String, project: String? = null): String
    /** Asks the AI to write a note body; returns the text. */
    suspend fun draftNote(project: String, title: String, body: String, prompt: String): String
}

/** [KnowledgeSource] over raw requests: builds the documented bodies ([KnowledgeBodies]) and decodes the replies. */
class RequestKnowledge(
    private val request: suspend (type: String, body: JsonObject, timeoutMs: Long?) -> JsonObject,
) : KnowledgeSource {
    override suspend fun settings() =
        RcJson.decodeFromJsonElement(KSettingsReply.serializer(), request("knowledgeSettings", KnowledgeBodies.EMPTY, null)).settings
    override suspend fun setSettings(patch: JsonObject) =
        RcJson.decodeFromJsonElement(KSettingsReply.serializer(), request("knowledgeSetSettings", KnowledgeBodies.setSettings(patch), null)).settings
    /** A big graph is a big reply: give it longer than a normal request. */
    override suspend fun graph(project: String?, notes: Boolean, repos: Boolean) =
        RcJson.decodeFromJsonElement(KGraph.serializer(), request("knowledgeGraph", KnowledgeBodies.graph(project, notes, repos), GRAPH_TIMEOUT_MS))
    override suspend fun addSession(sessionId: String, commit: Boolean) =
        RcJson.decodeFromJsonElement(KJobId.serializer(), request("knowledgeAddSession", KnowledgeBodies.addSession(sessionId, commit), null)).jobId
    override suspend fun job(jobId: String) = RcJson.decodeFromJsonElement(KJob.serializer(), request("knowledgeJob", KnowledgeBodies.job(jobId), null))
    override suspend fun commit(jobId: String) =
        RcJson.decodeFromJsonElement(KCommitReply.serializer(), request("knowledgeCommit", KnowledgeBodies.job(jobId), GRAPH_TIMEOUT_MS))
    override suspend fun discard(jobId: String) { request("knowledgeDiscard", KnowledgeBodies.job(jobId), null) }
    override suspend fun rebuild() = RcJson.decodeFromJsonElement(KJobId.serializer(), request("knowledgeRebuild", KnowledgeBodies.EMPTY, null)).jobId
    override suspend fun delete() { request("knowledgeDelete", KnowledgeBodies.EMPTY, null) }

    override suspend fun projects() =
        RcJson.decodeFromJsonElement(NotesProjectsReply.serializer(), request("notesProjects", KnowledgeBodies.EMPTY, null)).projects
    override suspend fun createProject(name: String) =
        RcJson.decodeFromJsonElement(NameReply.serializer(), request("notesCreateProject", KnowledgeBodies.createProject(name), null)).name
    override suspend fun readNote(id: String) =
        RcJson.decodeFromJsonElement(NoteDoc.serializer(), request("noteRead", KnowledgeBodies.noteId(id), null))
    override suspend fun saveNote(project: String, title: String, body: String, id: String?, baseMtime: Long?, baseHash: String?) =
        RcJson.decodeFromJsonElement(NoteSaveReply.serializer(), request("noteSave", KnowledgeBodies.saveNote(project, title, body, id, baseMtime, baseHash), null))
    override suspend fun renameNote(id: String, title: String) =
        RcJson.decodeFromJsonElement(NoteRenameReply.serializer(), request("noteRename", KnowledgeBodies.rename(id, title), null))
    override suspend fun deleteNote(id: String) { request("noteDelete", KnowledgeBodies.noteId(id), null) }
    override suspend fun keepNote(nodeId: String, project: String?) =
        RcJson.decodeFromJsonElement(NoteIdReply.serializer(), request("noteKeep", KnowledgeBodies.keepNote(nodeId, project), null)).id
    /** The AI writes the body: as slow as an extraction. */
    override suspend fun draftNote(project: String, title: String, body: String, prompt: String) =
        RcJson.decodeFromJsonElement(NoteDraftReply.serializer(), request("noteDraft", KnowledgeBodies.draft(project, title, body, prompt), DRAFT_TIMEOUT_MS)).body

    companion object {
        const val GRAPH_TIMEOUT_MS = 60_000L
        /** The daemon gives the AI 90 s to draft; wait a little longer than that. */
        const val DRAFT_TIMEOUT_MS = 95_000L
    }
}

val StoreKnowledge: KnowledgeSource by lazy { RequestKnowledge { t, b, ms -> Store.request(t, b, ms) } }

/**
 * The last knowledge settings seen, per computer, so the session top bar knows whether to offer "Add to graph"
 * without asking each time. Screens that read or change the settings write here.
 */
object KnowledgeCache {
    val settings = MutableStateFlow<Pair<String, KSettings>?>(null)
    fun put(machineId: String, s: KSettings) = settings.update { machineId to s }
    fun get(machineId: String?): KSettings? = settings.value?.takeIf { it.first == machineId }?.second

    /** The last graph shown, so coming back to the tab draws at once while a fresh copy loads. */
    @Volatile private var graph: Pair<String, KGraph>? = null
    fun putGraph(machineId: String, g: KGraph) { graph = machineId to g }
    fun graph(machineId: String?): KGraph? = graph?.takeIf { it.first == machineId }?.second

    fun clear() { settings.value = null; graph = null }
}
