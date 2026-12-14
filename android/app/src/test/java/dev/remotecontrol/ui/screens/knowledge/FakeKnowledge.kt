package dev.remotecontrol.ui.screens.knowledge

import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.model.KCommitReply
import dev.remotecontrol.model.KEdge
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.NoteDoc
import dev.remotecontrol.model.NoteRenameReply
import dev.remotecontrol.model.NoteSaveReply
import dev.remotecontrol.model.NotesProject
import dev.remotecontrol.model.RcJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** A computer that answers knowledge requests from memory and records what it was asked. */
class FakeKnowledge(
    var settings: KSettings = KSettings(enabled = true),
    var graph: KGraph = SAMPLE,
) : KnowledgeSource {
    val calls = mutableListOf<String>()
    /** Replies to `knowledgeJob`, in order; the last one repeats. */
    var jobs: MutableList<KJob> = mutableListOf()
    var settingsError: Exception? = null
    var setError: Exception? = null
    var addError: Exception? = null
    var graphGate: CompletableDeferred<Unit>? = null
    var commitReply = KCommitReply(2, 3, 1)
    /** What `noteRead` answers (null = a doc made from the id), what `noteSave` answers, and what `noteDraft` returns. */
    var noteDoc: NoteDoc? = null
    var saveReply: NoteSaveReply? = null
    var draftReply: String? = null
    /** Every `noteSave`: project, title, body, id, baseMtime, baseHash. */
    val saves = mutableListOf<List<Any?>>()
    var projectList: List<NotesProject> = emptyList()
    /** What `noteRename` answers (null = the same id, nothing relinked). */
    var renameReply: NoteRenameReply? = null
    /** Every `keepNote`: node id and project. */
    val kept = mutableListOf<Pair<String, String?>>()

    override suspend fun settings(): KSettings { calls += "settings"; settingsError?.let { throw it }; return settings }
    override suspend fun setSettings(patch: JsonObject): KSettings {
        calls += "set:$patch"
        setError?.let { throw it }
        val merged = JsonObject(RcJson.encodeToJsonElement(KSettings.serializer(), settings).jsonObject + patch)
        settings = RcJson.decodeFromJsonElement(KSettings.serializer(), merged)
        return settings
    }
    override suspend fun graph(project: String?, notes: Boolean, repos: Boolean): KGraph { calls += if (repos) "graph+repos" else "graph"; graphGate?.await(); return graph }
    override suspend fun addSession(sessionId: String, commit: Boolean): String { calls += "add:$sessionId"; addError?.let { throw it }; return "j1" }
    override suspend fun job(jobId: String): KJob { calls += "job:$jobId"; return if (jobs.size > 1) jobs.removeAt(0) else jobs.firstOrNull() ?: KJob() }
    override suspend fun commit(jobId: String): KCommitReply { calls += "commit:$jobId"; return commitReply }
    override suspend fun discard(jobId: String) { calls += "discard:$jobId" }
    override suspend fun rebuild(): String { calls += "rebuild"; return "r1" }
    override suspend fun delete() { calls += "delete"; graph = KGraph() }
    override suspend fun projects(): List<NotesProject> { calls += "projects"; return projectList }
    override suspend fun createProject(name: String): String { calls += "createProject:$name"; return name }
    override suspend fun readNote(id: String): NoteDoc { calls += "readNote:$id"; return noteDoc ?: NoteDoc(id, id.substringAfterLast('/').removeSuffix(".md"), id.substringAfter(':').substringBefore('/')) }
    override suspend fun saveNote(project: String, title: String, body: String, id: String?, baseMtime: Long?, baseHash: String?): NoteSaveReply {
        calls += "saveNote:$project/$title"; saves += listOf(project, title, body, id, baseMtime, baseHash)
        return saveReply ?: NoteSaveReply(id ?: "written:$project/$title.md")
    }
    override suspend fun renameNote(id: String, title: String): NoteRenameReply { calls += "renameNote:$id:$title"; return renameReply ?: NoteRenameReply(id) }
    override suspend fun deleteNote(id: String) { calls += "deleteNote:$id" }
    override suspend fun keepNote(nodeId: String, project: String?): String { calls += "keepNote:$nodeId"; kept += nodeId to project; return "written:${project ?: "rc"}/Kept.md" }
    override suspend fun draftNote(project: String, title: String, body: String, prompt: String): String { calls += "draftNote:$project/$title"; return draftReply ?: body }

    companion object {
        private fun n(id: String, type: String, label: String, project: String? = "rc", summary: String? = null, sessionId: String? = null, cwd: String? = "/p/rc", path: String? = null) =
            KNode(id, type, label, summary, project, cwd, path, sessionId = sessionId, createdAt = "2026-12-10T09:00:00Z", updatedAt = "2026-12-10T09:00:00Z")

        val SAMPLE = KGraph(
            listOf(
                n("chat:s1", KType.CHAT, "Fix LiveService crash", summary = "The app crashed with [[Foreground services]] timing out. Fixed by [[Stop by sending count 0]].", sessionId = "s1"),
                n("code:/p/rc/Live.kt", KType.CODE, "LiveService.kt", path = "/p/rc/app/LiveService.kt"),
                n("decision:d1", KType.DECISION, "Stop by sending count 0"),
                n("topic:fg", KType.TOPIC, "Foreground services", project = null, cwd = null),
                n("chat:s2", KType.CHAT, "Board share links", project = "shop", cwd = "/p/shop", sessionId = "s2"),
                n("design:/p/shop#a1", KType.DESIGN, "Login prototype", project = "shop", cwd = "/p/shop").copy(artifactId = "a1"),
            ),
            listOf(
                KEdge("chat:s1", "code:/p/rc/Live.kt", "touched"), KEdge("chat:s1", "decision:d1", "decided"), KEdge("chat:s1", "topic:fg", "about"),
                KEdge("code:/p/rc/Live.kt", "topic:fg", "about"), KEdge("design:/p/shop#a1", "chat:s2", "made"),
            ),
        )
    }
}
