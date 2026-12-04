package dev.remotecontrol.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class Choice(val id: String, val name: String)
data class Picker(val current: String?, val choices: List<Choice>)

/** Model and agent (mode) choices a CLI advertised over ACP. Either may be null when the CLI offers none. */
data class AgentOptions(val models: Picker?, val agents: Picker?)

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

fun agentOptions(info: JsonObject?): AgentOptions {
    if (info == null) return AgentOptions(null, null)
    val modes = info["modes"] as? JsonObject
    val agents = modes?.let { m ->
        val list = (m["availableModes"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { o -> Choice(o.s("id") ?: return@mapNotNull null, o.s("name") ?: o.s("id")!!) } }
        list?.takeIf { it.isNotEmpty() }?.let { Picker(m.s("currentModeId"), it) }
    }
    val fromConfig = (info["configOptions"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.firstOrNull { it.s("category") == "model" || it.s("id") == "model" }?.let { o ->
        val opts = (o["options"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { c -> Choice(c.s("value") ?: c.s("id") ?: return@mapNotNull null, c.s("name") ?: c.s("value") ?: "") } }
        opts?.takeIf { it.isNotEmpty() }?.let { Picker(o.s("currentValue"), it) }
    }
    val fromModels = (info["models"] as? JsonObject)?.let { m ->
        val list = (m["availableModels"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { o -> Choice(o.s("modelId") ?: return@mapNotNull null, o.s("name") ?: o.s("modelId")!!) } }
        list?.takeIf { it.isNotEmpty() }?.let { Picker(m.s("currentModelId"), it) }
    }
    return AgentOptions(fromConfig ?: fromModels, agents)
}
