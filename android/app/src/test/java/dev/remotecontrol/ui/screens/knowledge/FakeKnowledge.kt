package dev.remotecontrol.ui.screens.knowledge

import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.model.KCommitReply
import dev.remotecontrol.model.KEdge
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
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

    override suspend fun settings(): KSettings { calls += "settings"; settingsError?.let { throw it }; return settings }
    override suspend fun setSettings(patch: JsonObject): KSettings {
        calls += "set:$patch"
        setError?.let { throw it }
        val merged = JsonObject(RcJson.encodeToJsonElement(KSettings.serializer(), settings).jsonObject + patch)
        settings = RcJson.decodeFromJsonElement(KSettings.serializer(), merged)
        return settings
    }
    override suspend fun graph(project: String?): KGraph { calls += "graph"; graphGate?.await(); return graph }
    override suspend fun addSession(sessionId: String, commit: Boolean): String { calls += "add:$sessionId"; addError?.let { throw it }; return "j1" }
    override suspend fun job(jobId: String): KJob { calls += "job:$jobId"; return if (jobs.size > 1) jobs.removeAt(0) else jobs.firstOrNull() ?: KJob() }
    override suspend fun commit(jobId: String): KCommitReply { calls += "commit:$jobId"; return commitReply }
    override suspend fun discard(jobId: String) { calls += "discard:$jobId" }
    override suspend fun rebuild(): String { calls += "rebuild"; return "r1" }
    override suspend fun delete() { calls += "delete"; graph = KGraph() }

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
