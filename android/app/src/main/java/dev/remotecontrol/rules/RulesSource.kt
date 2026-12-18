package dev.remotecontrol.rules

import dev.remotecontrol.model.MemoryDoc
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.model.RulesAddReply
import dev.remotecontrol.model.RulesList
import dev.remotecontrol.model.RulesText
import dev.remotecontrol.model.RulesWriteReply
import dev.remotecontrol.state.Store
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Every rules request (feature `rules`). Screens take one, so tests can answer from memory. [scope] is "global" or "project". */
interface RulesSource {
    suspend fun list(project: String): RulesList
    suspend fun read(scope: String, project: String): RulesText
    /** Saves the whole file; fails with code `conflict` when it changed since [baseMtime]. Returns the new version. */
    suspend fun write(scope: String, project: String, text: String, baseMtime: Long?): RulesWriteReply
    /** One rule; the computer decides whether it belongs to this project or every project. */
    suspend fun add(project: String, text: String): RulesAddReply
    suspend fun readMemory(project: String, file: String): MemoryDoc
    suspend fun deleteMemory(project: String, file: String)
}

/** [RulesSource] over raw requests. */
class RequestRules(private val request: suspend (type: String, body: JsonObject) -> JsonObject) : RulesSource {
    private fun body(vararg kv: Pair<String, Any?>) = buildJsonObject {
        kv.forEach { (k, v) -> when (v) { null -> Unit; is String -> put(k, v); is Long -> put(k, v); else -> put(k, JsonPrimitive(v.toString())) } }
    }
    override suspend fun list(project: String) = RcJson.decodeFromJsonElement(RulesList.serializer(), request("rulesList", body("project" to project)))
    override suspend fun read(scope: String, project: String) = RcJson.decodeFromJsonElement(RulesText.serializer(), request("rulesRead", body("scope" to scope, "project" to project)))
    override suspend fun write(scope: String, project: String, text: String, baseMtime: Long?) =
        RcJson.decodeFromJsonElement(RulesWriteReply.serializer(), request("rulesWrite", body("scope" to scope, "project" to project, "text" to text, "baseMtime" to baseMtime)))
    override suspend fun add(project: String, text: String) = RcJson.decodeFromJsonElement(RulesAddReply.serializer(), request("rulesAdd", body("project" to project, "text" to text)))
    override suspend fun readMemory(project: String, file: String) = RcJson.decodeFromJsonElement(MemoryDoc.serializer(), request("memoryRead", body("project" to project, "file" to file)))
    override suspend fun deleteMemory(project: String, file: String) { request("memoryDelete", body("project" to project, "file" to file)) }
}

/** The real one, through the connected computer. */
val StoreRules: RulesSource = RequestRules { type, b -> Store.request(type, b) }
