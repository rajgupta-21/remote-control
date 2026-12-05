package dev.remotecontrol.preview

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import dev.remotecontrol.model.NetRecord
import dev.remotecontrol.model.NetSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

const val NET_RING = 500
const val CONSOLE_RING = 1000
private const val ASK_BODY = 2048

data class ConsoleEntry(val level: String, val text: String, val stack: String? = null, val source: String? = null, val line: Int? = null, val time: Long = System.currentTimeMillis())
data class InspectResult(val selector: String, val width: Int, val height: Int, val html: String, val styles: Map<String, String> = emptyMap())

sealed interface BridgeMsg {
    data class Console(val entry: ConsoleEntry) : BridgeMsg
    data class Inspect(val result: InspectResult) : BridgeMsg
}

/** Console and network entries per preview, newest last, capped. */
class PreviewState {
    private val nets = HashMap<String, SnapshotStateList<NetSummary>>()
    private val consoles = HashMap<String, SnapshotStateList<ConsoleEntry>>()
    fun net(id: String): SnapshotStateList<NetSummary> = nets.getOrPut(id) { mutableStateListOf() }
    fun console(id: String): SnapshotStateList<ConsoleEntry> = consoles.getOrPut(id) { mutableStateListOf() }
    /** A (re)opened preview starts with empty lists: a new proxy restarts its request ids. */
    fun clear(id: String) { net(id).clear(); console(id).clear() }
    fun addNet(id: String, s: NetSummary) { val l = net(id); l += s; if (l.size > NET_RING) l.removeRange(0, l.size - NET_RING) }
    fun addConsole(id: String, e: ConsoleEntry) { val l = console(id); l += e; if (l.size > CONSOLE_RING) l.removeRange(0, l.size - CONSOLE_RING) }
}

private fun argText(e: kotlinx.serialization.json.JsonElement): String = when (e) {
    is JsonPrimitive -> e.contentOrNull ?: "null"
    else -> e.toString()
}

/** A message the page script posted through the bridge. */
fun parseBridge(json: String): BridgeMsg? = runCatching {
    val o = Json.parseToJsonElement(json).jsonObject
    fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
    when (s("type")) {
        "console" -> BridgeMsg.Console(ConsoleEntry(
            level = s("level") ?: "log", text = (o["args"] as? JsonArray)?.joinToString(" ") { argText(it) } ?: "",
            stack = s("stack")?.takeIf { it.isNotBlank() }, source = s("source"), line = (o["line"] as? JsonPrimitive)?.intOrNull,
        ))
        "inspect" -> BridgeMsg.Inspect(InspectResult(
            selector = s("selector") ?: "", width = (o["w"] as? JsonPrimitive)?.intOrNull ?: 0, height = (o["h"] as? JsonPrimitive)?.intOrNull ?: 0,
            html = s("html") ?: "", styles = (o["styles"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.contentOrNull ?: "" } ?: emptyMap(),
        ))
        else -> null
    }
}.getOrNull()

fun askConsole(e: ConsoleEntry): String {
    val what = when (e.level) { "error" -> "an error"; "warn" -> "a warning"; else -> "this" }
    return "The preview logged $what:\n```\n${e.text}${e.stack?.let { "\n$it" } ?: ""}\n```\n"
}

fun askNetwork(r: NetRecord): String {
    val outcome = r.error?.let { "failed ($it)" } ?: "returned ${r.status}"
    val lines = listOfNotNull(
        "${r.method} ${r.url} → ${r.error ?: r.status}",
        r.reqBody?.let { "request: ${it.take(ASK_BODY)}" },
        r.resBody?.let { "response: ${it.take(ASK_BODY)}" },
    )
    return "This request in the preview $outcome:\n```\n${lines.joinToString("\n")}\n```\n"
}

fun askElement(i: InspectResult): String = "About this element in the preview (${i.selector}):\n```html\n${i.html}\n```\n"

