package dev.remotecontrol.ui.screens.session.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.NetRecord
import dev.remotecontrol.model.NetSummary
import dev.remotecontrol.preview.ConsoleEntry
import dev.remotecontrol.preview.askConsole
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

// ---------- Network ----------

private val NET_KINDS = listOf("All", "Fetch", "Doc", "JS", "CSS", "Img", "Font", "Other")

/** Which filter chip a request belongs to, from its content type and path. */
fun netKind(n: NetSummary): String {
    val t = n.type.lowercase(); val u = n.url.substringBefore('?').lowercase()
    return when {
        "json" in t || "text/plain" in t || u.contains("/api/") -> "Fetch"
        "html" in t -> "Doc"
        "javascript" in t || u.endsWith(".js") || u.endsWith(".mjs") -> "JS"
        "css" in t || u.endsWith(".css") -> "CSS"
        t.startsWith("image/") || Regex("\\.(png|jpe?g|gif|svg|webp|avif|ico)$").containsMatchIn(u) -> "Img"
        "font" in t || Regex("\\.(woff2?|ttf|otf)$").containsMatchIn(u) -> "Font"
        else -> "Other"
    }
}

private enum class NetSort(val label: String) { Time("Newest"), Duration("Slowest"), Size("Largest"), Status("Status") }

/** Browser-style request list: type chips, text filter, errors only, sort, and a timing bar per row. */
@Composable
fun NetworkPane(nets: List<NetSummary>, onOpen: (NetSummary) -> Unit, onClear: () -> Unit) {
    var kind by rememberSaveable { mutableStateOf("All") }
    var q by rememberSaveable { mutableStateOf("") }
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    val shown = nets.filter { n ->
        (kind == "All" || netKind(n) == kind) && (q.isBlank() || n.url.contains(q, true) || n.method.contains(q, true)) && (!errorsOnly || n.status >= 400 || n.error != null)
    }.let { l ->
        when (NetSort.entries[sort]) {
            NetSort.Time -> l.reversed()
            NetSort.Duration -> l.sortedByDescending { it.ms }
            NetSort.Size -> l.sortedByDescending { it.size }
            NetSort.Status -> l.sortedByDescending { if (it.error != null) 999 else it.status }
        }
    }
    val maxMs = (shown.maxOfOrNull { it.ms } ?: 1L).coerceAtLeast(1L)
    Column(Modifier.fillMaxSize()) {
        FilterBar(q, { q = it }, "Filter URL or method") {
            Chip(if (errorsOnly) "Errors ✓" else "Errors", selected = errorsOnly) { errorsOnly = !errorsOnly }
            Chip(NetSort.entries[sort].label, icon = R.drawable.ic_filter) { sort = (sort + 1) % NetSort.entries.size }
            IconBtn(R.drawable.ic_trash, "Clear", onClear, tint = Rc.faint)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            NET_KINDS.forEach { k -> val c = if (k == "All") nets.size else nets.count { netKind(it) == k }; if (k == "All" || c > 0) Chip("$k $c", selected = kind == k) { kind = k } }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (shown.isEmpty()) item { EmptyState(if (nets.isEmpty()) "No requests yet." else "Nothing matches.") }
            items(shown, key = { it.id }) { n ->
                val bad = n.status >= 400 || n.error != null
                Column(Modifier.fillMaxWidth().clickable { onOpen(n) }.padding(horizontal = 12.dp, vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(n.method, style = RcType.mono10.copy(color = Rc.faint), modifier = Modifier.width(44.dp))
                        Text(n.url.substringBefore('?'), style = RcType.mono10.copy(color = if (bad) Rc.coral else Rc.text), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(n.error?.let { "failed" } ?: "${n.status}", style = RcType.mono10.copy(color = if (bad) Rc.coral else Rc.mint), modifier = Modifier.padding(horizontal = 6.dp))
                        Text(size(n.size), style = RcType.mono10.copy(color = Rc.faint), modifier = Modifier.width(48.dp))
                        Text("${n.ms} ms", style = RcType.mono10.copy(color = Rc.faint))
                    }
                    // waterfall-style bar: this request's duration relative to the slowest shown
                    Box(Modifier.padding(start = 44.dp, top = 3.dp).fillMaxWidth().height(2.dp).clip(RoundedCornerShape(2.dp)).background(Rc.hair)) {
                        Box(Modifier.fillMaxWidth((n.ms.toFloat() / maxMs).coerceIn(0.02f, 1f)).height(2.dp).background(if (bad) Rc.coral else Rc.accent))
                    }
                }
            }
        }
    }
}

fun size(b: Long) = when { b >= 1_048_576 -> "%.1f MB".format(b / 1_048_576.0); b >= 1024 -> "${b / 1024} kB"; else -> "$b B" }

private val prettyJson = Json { prettyPrint = true }

/** Pretty-prints JSON bodies; anything else is returned unchanged. */
fun prettyBody(body: String?): String? = body?.let { b ->
    runCatching { prettyJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(b)) }.getOrDefault(b)
}

private fun headerText(h: Map<String, JsonElement>) = h.entries.joinToString("\n") { "${it.key}: ${it.value.toString().trim('"')}" }

/** `curl` command that repeats this request (against the dev server's own address). */
fun curlOf(r: NetRecord): String = buildString {
    append("curl -X ").append(r.method).append(" '").append(r.url.replace("'", "'\\''")).append("'")
    r.reqHeaders.forEach { (k, v) -> if (k.lowercase() !in setOf("host", "content-length", "cookie", "connection")) append(" \\\n  -H '").append(k).append(": ").append(v.toString().trim('"').replace("'", "'\\''")).append("'") }
    r.reqBody?.let { append(" \\\n  --data-raw '").append(it.replace("'", "'\\''")).append("'") }
}

/** Request detail body, tabbed like DevTools: Headers · Payload · Response · Timing, with copy actions. */
@Composable
fun NetDetailBody(r: NetRecord) {
    // failed requests open on the response (what went wrong); others on headers
    var tab by rememberSaveable(r.id) { mutableIntStateOf(if (r.status >= 400 || r.error != null) 2 else 0) }
    val clip = LocalClipboardManager.current
    Text(r.error?.let { "Failed: $it" } ?: "${r.status} · ${r.type.ifEmpty { "—" }} · ${size(r.resSize)} · ${r.end - r.start} ms", style = RcType.small11_5)
    Row(Modifier.padding(vertical = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("Copy as cURL", icon = R.drawable.ic_copy) { clip.setText(AnnotatedString(curlOf(r))) }
        Chip("Copy response", icon = R.drawable.ic_copy) { clip.setText(AnnotatedString(r.resBody.orEmpty())) }
        Chip("Copy URL", icon = R.drawable.ic_copy) { clip.setText(AnnotatedString(r.url)) }
    }
    Segmented(listOf("Headers", "Payload", "Response", "Timing"), tab) { tab = it }
    when (tab) {
        0 -> { Block("Request", headerText(r.reqHeaders)); Block("Response", headerText(r.resHeaders)) }
        1 -> Block("Body", prettyBody(r.reqBody) ?: "(no request body)")
        2 -> Block(if (r.truncated) "Body (first 64 KB)" else "Body", prettyBody(r.resBody) ?: if (r.resSize > 0) "(binary or not captured — ${size(r.resSize)})" else "(empty)")
        else -> {
            val total = (r.end - r.start).coerceAtLeast(1)
            TimingRow("Waiting (first byte)", r.ttfb - r.start, total, Rc.amber, 0)
            TimingRow("Download", r.end - r.ttfb, total, Rc.accent, r.ttfb - r.start)
            Text("Total ${total} ms", style = RcType.small11_5, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun Block(title: String, body: String) {
    Text(title, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
    Text(body, style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Rc.sunken).padding(8.dp))
}

@Composable
private fun TimingRow(label: String, ms: Long, total: Long, color: androidx.compose.ui.graphics.Color, offset: Long) {
    Column(Modifier.padding(top = 8.dp)) {
        Text("$label · $ms ms", style = RcType.small11_5)
        Box(Modifier.padding(top = 3.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Rc.hair)) {
            Row(Modifier.fillMaxWidth()) {
                if (offset > 0) Box(Modifier.weight(offset.toFloat()).height(6.dp))
                Box(Modifier.weight(ms.coerceAtLeast(1).toFloat()).height(6.dp).background(color))
                val rest = total - offset - ms
                if (rest > 0) Box(Modifier.weight(rest.toFloat()).height(6.dp))
            }
        }
    }
}

// ---------- Console ----------

private val LEVELS = listOf("All", "Errors", "Warnings", "Info", "Logs")

/** Console with level and text filters, repeated messages grouped (×N), and a JS line that runs in the page. */
@Composable
fun ConsolePane(list: List<ConsoleEntry>, agent: String, onAsk: (String) -> Unit, onClear: () -> Unit, onEval: ((String, (String) -> Unit) -> Unit)?) {
    var level by rememberSaveable { mutableIntStateOf(0) }
    var q by rememberSaveable { mutableStateOf("") }
    var js by rememberSaveable { mutableStateOf("") }
    val results = remember { mutableStateListOf<ConsoleEntry>() }
    val history = remember { mutableStateListOf<String>() }
    val all = (list + results).sortedBy { it.time }
    val shown = all.filter { e ->
        when (level) { 1 -> e.level == "error"; 2 -> e.level == "warn"; 3 -> e.level == "info"; 4 -> e.level == "log" || e.level == "debug"; else -> true } &&
            (q.isBlank() || e.text.contains(q, true))
    }
    // group consecutive identical messages
    val grouped = mutableListOf<Pair<ConsoleEntry, Int>>()
    for (e in shown) { val last = grouped.lastOrNull(); if (last != null && last.first.text == e.text && last.first.level == e.level) grouped[grouped.size - 1] = last.first to last.second + 1 else grouped += e to 1 }
    Column(Modifier.fillMaxSize()) {
        FilterBar(q, { q = it }, "Filter messages") {
            Chip(LEVELS[level], icon = R.drawable.ic_filter) { level = (level + 1) % LEVELS.size }
            IconBtn(R.drawable.ic_trash, "Clear", { results.clear(); onClear() }, tint = Rc.faint)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true) {
            if (grouped.isEmpty()) item { EmptyState("Nothing logged yet.") }
            items(grouped.reversed()) { (e, n) ->
                val color = when (e.level) { "error" -> Rc.coral; "warn" -> Rc.amber; "info" -> Rc.sky; "result" -> Rc.accentHi; else -> Rc.soft }
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        if (n > 1) Text("×$n", style = RcType.mono10.copy(color = Rc.faint), modifier = Modifier.padding(end = 6.dp))
                        Text(e.text, style = RcType.mono10.copy(color = color), maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (e.level == "error" || e.level == "warn") Text("Ask $agent", style = RcType.small11_5.copy(color = Rc.accent), modifier = Modifier.clickable { onAsk(askConsole(e)) }.padding(start = 8.dp))
                    }
                    e.stack?.let { Text(it.lines().take(3).joinToString("\n"), style = RcType.mono10.copy(color = Rc.faint), maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    if (e.source != null && e.line != null) Text("${e.source.substringAfterLast('/')}:${e.line}", style = RcType.mono10.copy(color = Rc.faint))
                }
            }
        }
        if (onEval != null) Row(Modifier.fillMaxWidth().background(Rc.sunken).padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("›", style = RcType.mono11.copy(color = Rc.accent), modifier = Modifier.padding(end = 6.dp))
            Box(Modifier.weight(1f)) {
                if (js.isEmpty()) Text("Run JavaScript in the page", style = RcType.mono10.copy(color = Rc.faint))
                BasicTextField(js, { js = it }, singleLine = true, textStyle = RcType.mono11, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = {
                        val code = js.trim(); if (code.isEmpty()) return@KeyboardActions
                        history += code; js = ""
                        results += ConsoleEntry("log", "› $code")
                        onEval(code) { out -> results += ConsoleEntry("result", out) }
                    }))
            }
            if (history.isNotEmpty()) IconBtn(R.drawable.ic_history, "Previous command", { js = history.last() }, tint = Rc.faint)
        }
    }
}

@Composable
private fun FilterBar(q: String, onQ: (String) -> Unit, hint: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(Rc.sunken).padding(horizontal = 8.dp, vertical = 6.dp)) {
            if (q.isEmpty()) Text(hint, style = RcType.mono10.copy(color = Rc.faint))
            BasicTextField(q, onQ, singleLine = true, textStyle = RcType.mono10, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth())
        }
        trailing()
    }
}
