package dev.remotecontrol.knowledge

import dev.remotecontrol.model.KCommitReply
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KJobId
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KSettingsReply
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
    suspend fun graph(project: String? = null): KGraph
    /** Starts extracting a live or saved session; returns the job id. [commit] = merge without review. */
    suspend fun addSession(sessionId: String, commit: Boolean = false): String
    suspend fun job(jobId: String): KJob
    suspend fun commit(jobId: String): KCommitReply
    suspend fun discard(jobId: String)
    /** Rebuilds from designs, project notes and recent sessions (auto-commits); returns the job id. */
    suspend fun rebuild(): String
    /** Removes the graph (not the vault files). */
    suspend fun delete()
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
    override suspend fun graph(project: String?) =
        RcJson.decodeFromJsonElement(KGraph.serializer(), request("knowledgeGraph", KnowledgeBodies.graph(project), GRAPH_TIMEOUT_MS))
    override suspend fun addSession(sessionId: String, commit: Boolean) =
        RcJson.decodeFromJsonElement(KJobId.serializer(), request("knowledgeAddSession", KnowledgeBodies.addSession(sessionId, commit), null)).jobId
    override suspend fun job(jobId: String) = RcJson.decodeFromJsonElement(KJob.serializer(), request("knowledgeJob", KnowledgeBodies.job(jobId), null))
    override suspend fun commit(jobId: String) =
        RcJson.decodeFromJsonElement(KCommitReply.serializer(), request("knowledgeCommit", KnowledgeBodies.job(jobId), GRAPH_TIMEOUT_MS))
    override suspend fun discard(jobId: String) { request("knowledgeDiscard", KnowledgeBodies.job(jobId), null) }
    override suspend fun rebuild() = RcJson.decodeFromJsonElement(KJobId.serializer(), request("knowledgeRebuild", KnowledgeBodies.EMPTY, null)).jobId
    override suspend fun delete() { request("knowledgeDelete", KnowledgeBodies.EMPTY, null) }

    companion object { const val GRAPH_TIMEOUT_MS = 60_000L }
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
