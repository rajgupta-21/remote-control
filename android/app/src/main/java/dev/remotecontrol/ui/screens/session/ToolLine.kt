package dev.remotecontrol.ui.screens.session

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.constants.Constants
import dev.remotecontrol.model.Item
import dev.remotecontrol.ui.components.CopyChoice
import dev.remotecontrol.ui.components.CopyMenu
import dev.remotecontrol.ui.components.DeltaText
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.shimmer
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

fun toolIcon(t: Item.Tool): Int = when {
    t.subAgent != null -> R.drawable.ic_agents
    else -> when (t.kind) {
        "read" -> R.drawable.ic_eye
        "search" -> R.drawable.ic_search
        "fetch" -> R.drawable.ic_globe
        "edit", "delete", "move" -> R.drawable.ic_edit
        "execute" -> R.drawable.ic_term
        "think" -> R.drawable.ic_spark
        else -> R.drawable.ic_zap
    }
}

/** The text a tool line shows: "Started agent X" for a sub-agent, the command for a generically named shell step, else its title. */
private val BROWSER_TOOL = Regex("^mcp__rc-notes__browser_(\\w+)$")
private val BROWSER_WORDS = mapOf("open" to "Opened a page", "snapshot" to "Read the page", "click" to "Tapped on the page", "type" to "Filled in a field", "select" to "Chose an option", "press" to "Pressed a key",
    "scroll" to "Scrolled the page", "back" to "Went back a page", "wait" to "Waited for the page", "tabs" to "Looked at the tabs", "size" to "Changed the page size", "screenshot" to "Took a picture of the page", "ask_person" to "Asked you to help in the browser")
fun toolTitle(t: Item.Tool): String = BROWSER_TOOL.find(t.title)?.let { BROWSER_WORDS[it.groupValues[1]] ?: "Used the browser" } ?: t.subAgent?.let { "Started agent $it" } ?: commandSummary(t) ?: t.title

/** Titles some CLIs give every shell step (kiro-cli: "Run Command"), which say nothing on their own. */
private val GENERIC_SHELL = setOf("run command", "shell", "bash", "execute", "terminal")

/** The command to show instead of a generic shell title; null when the title already says something or no command came. */
fun commandSummary(t: Item.Tool): String? =
    t.command?.trim()?.takeIf { t.kind == "execute" && it.isNotEmpty() && t.title.trim().lowercase() in GENERIC_SHELL }

/** Three or more finished tool steps in a row, shown as one line ("Ran 3 commands · read 1 file") that opens on tap. */
data class ToolGroup(val tools: List<Item.Tool>) {
    val id: String get() = "group-" + tools.first().id
    fun summary(): String {
        fun n(k: Int, one: String, many: String) = "$k ${if (k == 1) one else many}"
        val ran = tools.count { it.kind == "execute" }
        val read = tools.count { it.kind == "read" || it.kind == "search" }
        val other = tools.size - ran - read
        return listOfNotNull(
            if (ran > 0) "Ran " + n(ran, "command", "commands") else null,
            if (read > 0) (if (ran > 0) "read " else "Read ") + n(read, "file", "files") else null,
            if (other > 0) (if (ran + read > 0) "" else "Used ") + n(other, "other step", "other steps") else null,
        ).joinToString(" · ")
    }
}

private fun groupable(i: Item) = i is Item.Tool && i.subAgent == null && i.status == "completed"

/** The chat's rows: runs of [GROUP_MIN]+ finished tool steps fold into a [ToolGroup]; failed, running and agent steps stay visible. */
fun groupTools(items: List<Item>): List<Any> {
    val out = ArrayList<Any>(items.size)
    var run = ArrayList<Item.Tool>()
    fun flush() { if (run.size >= GROUP_MIN) out += ToolGroup(run) else out.addAll(run); run = ArrayList() }
    for (i in items) if (groupable(i)) run += i as Item.Tool else { flush(); out += i }
    flush()
    return out
}

private const val GROUP_MIN = 3

private val FILE_NAME = Regex("""^[\w.@~+-]*\w\.[A-Za-z][A-Za-z0-9]{0,7}$""")

/** The first file path or file name in a tool title ("Read src/lib/cart.ts" -> "src/lib/cart.ts"), or null. */
fun pathInTitle(title: String): String? = title.split(Regex("\\s+"))
    .map { it.trim('`', '\'', '"', '(', ')', ',', ';', ':') }
    .firstOrNull { it.isNotEmpty() && "://" !in it && ('/' in it || FILE_NAME.matches(it)) }

/** What a tool line's copy menu offers: the file name and path (when known), the command (execute), and the full title. */
fun toolCopyChoices(t: Item.Tool): List<CopyChoice> {
    val out = mutableListOf<CopyChoice>()
    val paths = t.paths.ifEmpty { listOfNotNull(if (t.kind == "execute") null else pathInTitle(t.title)) }
    if (paths.size == 1) {
        val p = paths[0]
        val name = p.trimEnd('/').substringAfterLast('/')
        if (name.isNotEmpty() && name != p) out += CopyChoice("Copy file name", name)
        out += CopyChoice("Copy path", p)
    } else if (paths.size > 1) out += CopyChoice("Copy paths", paths.joinToString("\n"))
    if (t.kind == "execute") (t.command ?: t.title).trim().removeSurrounding("`").trim().takeIf { it.isNotEmpty() }?.let { out += CopyChoice("Copy command", it) }
    out += CopyChoice("Copy full title", toolTitle(t))
    return out.distinctBy { it.text }
}

/**
 * One quiet line per tool call; tap to see its output, long-press for the copy menu (file name, path, command,
 * full title). The active one shimmers.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ToolLine(t: Item.Tool, active: Boolean) {
    var open by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val failed = t.status == "failed"
    val title = toolTitle(t)
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Box {
            Row(
                Modifier.fillMaxWidth()
                    .combinedClickable(
                        onClickLabel = if (t.output != null) (if (open) "Hide output" else "Show output") else null,
                        onLongClickLabel = "Copy",
                        onLongClick = { menu = true },
                    ) { if (t.output != null) open = !open }
                    .semantics { customActions = listOf(CustomAccessibilityAction("Copy") { menu = true; true }) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RcIcon(toolIcon(t), tint = if (failed) Rc.coral else Rc.faint, size = 14.dp)
                Text(
                    title,
                    style = (if (t.command != null && commandSummary(t) != null) RcType.mono10 else RcType.small11_5).copy(color = if (failed) Rc.coral else Rc.soft),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).shimmer(active),
                )
                DeltaText(t.added, t.removed)
            }
            CopyMenu(menu, { menu = false }, remember(t) { toolCopyChoices(t) }, full = title)
        }
        if (open && t.output != null) {
            val lines = t.output.lines()
            val shown = if (all) lines else lines.take(Constants.TOOL_OUTPUT_PREVIEW_LINES)
            Column(Modifier.padding(start = 22.dp, top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(10.dp)) {
                SelectionContainer { Text(shown.joinToString("\n"), style = RcType.mono10.copy(color = Rc.soft)) }
                if (!all && lines.size > shown.size) Text("Show all ${lines.size} lines", style = RcType.small11_5.copy(color = Rc.accentHi), modifier = Modifier.padding(top = 6.dp).clickable { all = true })
            }
        }
    }
}

/** A folded run of tool steps: one quiet line; tap to show each step. */
@Composable
fun ToolGroupLine(g: ToolGroup, activeId: String?) {
    var open by remember(g.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().animateContentSize().testTag("tool-group")) {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Hide steps" else "Show steps") { open = !open }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RcIcon(if (open) R.drawable.ic_chev_up else R.drawable.ic_chev, tint = Rc.faint, size = 14.dp)
            Text(g.summary(), style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (open) Column(Modifier.padding(start = 22.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { g.tools.forEach { ToolLine(it, active = it.id == activeId) } }
    }
}
