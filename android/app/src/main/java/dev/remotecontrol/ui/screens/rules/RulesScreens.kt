package dev.remotecontrol.ui.screens.rules

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.MemoryDoc
import dev.remotecontrol.model.RulesList
import dev.remotecontrol.net.RcException
import dev.remotecontrol.rules.RulesSource
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.SectionTitle
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Plain words for a load or save that failed; never blames the user. */
private fun problem(e: Exception) = (e as? RcException)?.message?.takeIf { it.isNotBlank() } ?: "Couldn't reach your computer. Check that it's online and try again."

/** The colour of a memory's type tag (feedback / project / reference / user). */
@Composable
private fun TypeTag(type: String) {
    val c = when (type) { "feedback" -> Rc.violet; "project" -> Rc.accentHi; "reference" -> Rc.mint; else -> Rc.soft }
    Text(type.ifBlank { "note" }, style = RcType.tiny11.copy(color = c), maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(c.copy(alpha = 0.14f)).padding(horizontal = Rc.space.s, vertical = 2.dp))
}


/**
 * Library → Rules (board screen 10): one box to add a rule (the computer decides where it goes), the two rules files
 * both CLIs follow, and what Claude remembered about the project.
 */
@Composable
fun RulesPane(project: String, source: RulesSource, onOpenRules: (scope: String) -> Unit, onOpenMemory: (file: String) -> Unit, modifier: Modifier = Modifier) {
    var list by remember(project) { mutableStateOf<RulesList?>(null) }
    var error by remember(project) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(project, reload) {
        try { list = source.list(project); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = problem(e) }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.padding(horizontal = Rc.gutter).padding(top = Rc.space.m).fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.raised)
                .padding(start = Rc.space.m, end = Rc.space.xs, top = Rc.space.xs, bottom = Rc.space.xs),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.s),
        ) {
            Box(Modifier.weight(1f)) {
                if (draft.isEmpty()) Text("Add a rule, e.g. “never restart the daemon”", style = RcType.body13.copy(color = Rc.faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(draft, { draft = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("rule-input"))
            }
            RcButton("Add", modifier = Modifier.testTag("rule-add"), enabled = draft.isNotBlank() && !adding) {
                val text = draft.trim()
                adding = true
                scope.launch {
                    try { source.add(project, text); draft = ""; reload++ }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { error = problem(e) }
                    finally { adding = false }
                }
            }
        }
        Text("rc puts it in this project's rules or everyone's, whichever fits.", style = RcType.small11_5,
            modifier = Modifier.padding(horizontal = Rc.gutter + Rc.space.xs).padding(top = Rc.space.s))
        error?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral), modifier = Modifier.padding(horizontal = Rc.gutter + Rc.space.xs).padding(top = Rc.space.s)) }
        val l = list ?: return@Column
        SectionTitle("Rules the AI follows")
        Group {
            GroupItem(
                "Every project", subtitle = if (l.global.exists) l.global.sections.take(3).joinToString(" · ").ifEmpty { "Your rules for all projects" } else "No rules yet. Add one above",
                leading = { RcIcon(R.drawable.ic_globe) }, trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint, size = Rc.space.l) },
                modifier = Modifier.testTag("rules-global"), onClick = { onOpenRules("global") },
            )
            GroupItem(
                "This project", subtitle = if (l.project.exists) l.project.sections.take(3).joinToString(" · ").ifEmpty { "Rules for this project" } else "No rules yet. Add one above",
                divider = true, leading = { RcIcon(R.drawable.ic_folder) }, trailing = { RcIcon(R.drawable.ic_right, tint = Rc.faint, size = Rc.space.l) },
                modifier = Modifier.testTag("rules-project"), onClick = { onOpenRules("project") },
            )
        }
        SectionTitle("What the AI remembered")
        if (l.memories.isEmpty()) EmptyState("Nothing yet. Claude saves things here as it learns how you work.")
        else Group {
            l.memories.forEachIndexed { i, mem ->
                GroupItem(mem.name.ifBlank { mem.file.removeSuffix(".md") }, subtitle = mem.description.ifBlank { null }, divider = i > 0,
                    leading = { TypeTag(mem.type) }, modifier = Modifier.testTag("memory-${mem.file}"), onClick = { onOpenMemory(mem.file) })
            }
        }
        Spacer(Modifier.height(Rc.space.xl))
    }
}

/**
 * Edit one rules file (board screen 11). Saving sends the version it started from, so an edit made on the computer
 * in the meantime is never overwritten; Back with unsaved changes asks first.
 */
@Composable
fun RuleEditorScreen(scope: String, project: String, source: RulesSource, followedBy: List<String>, onBack: () -> Unit) {
    var text by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf("") }
    var base by remember { mutableStateOf<Long?>(null) }
    var path by remember { mutableStateOf("") }
    var conflict by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val co = rememberCoroutineScope()
    LaunchedEffect(scope, project, reload) {
        try { val r = source.read(scope, project); text = r.text; saved = r.text; base = r.mtime; path = r.path; conflict = false; error = null }
        catch (e: CancellationException) { throw e } catch (e: Exception) { error = problem(e) }
    }
    val dirty = text != null && text != saved
    BackHandler(dirty) { asking = true }
    RcScreen(header = {
        TopBar(if (scope == "global") "Every project" else "This project", subtitle = path.ifBlank { null }, onBack = { if (dirty) asking = true else onBack() }) {
            RcButton("Save", modifier = Modifier.padding(end = Rc.space.s).testTag("rules-save"), enabled = dirty && !saving) {
                val t = text ?: return@RcButton
                saving = true
                co.launch {
                    try { val r = source.write(scope, project, t, base); base = r.mtime; saved = t; conflict = false; error = r.warning }
                    catch (e: CancellationException) { throw e }
                    catch (e: RcException) { if (e.code == "conflict") conflict = true else error = problem(e) }
                    catch (e: Exception) { error = problem(e) }
                    finally { saving = false }
                }
            }
        }
    }) {
        if (followedBy.isNotEmpty()) Row(Modifier.padding(horizontal = Rc.gutter, vertical = Rc.space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.s)) {
            Text("Followed by", style = RcType.small11_5)
            followedBy.forEach { Text(it, style = RcType.tiny11.copy(color = Rc.text), modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(Rc.raised).padding(horizontal = Rc.space.s, vertical = 2.dp)) }
        }
        if (conflict) Row(Modifier.padding(horizontal = Rc.gutter, vertical = Rc.space.xs).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("This file changed on your computer. Reload to see the new version; your text stays here until you do.", style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.weight(1f))
            TextButton({ reload++ }) { Text("Reload", style = RcType.label13.copy(color = Rc.accentHi)) }
        }
        error?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral), modifier = Modifier.padding(horizontal = Rc.gutter, vertical = Rc.space.xs)) }
        val t = text
        if (t == null) { if (error == null) Text("Loading…", style = RcType.small11_5, modifier = Modifier.padding(Rc.gutter)); return@RcScreen }
        Box(Modifier.padding(horizontal = Rc.space.m).padding(bottom = Rc.space.m).fillMaxSize().clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.sunken).padding(Rc.space.m)) {
            BasicTextField(t, { text = it }, textStyle = RcType.mono11, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("rules-text"))
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Rc.raised,
        title = { Text("Discard your changes?", style = RcType.sheet16) },
        text = { Text("Your edits to these rules haven't been saved.", style = RcType.body13.copy(color = Rc.soft)) },
        confirmButton = { TextButton({ asking = false; onBack() }) { Text("Discard", style = RcType.label13.copy(color = Rc.coral)) } },
        dismissButton = { TextButton({ asking = false }) { Text("Keep editing", style = RcType.label13) } },
    )
}

/** One remembered thing: read it, or delete it when it's wrong (asks first, naming it). */
@Composable
fun MemoryScreen(project: String, file: String, source: RulesSource, onBack: () -> Unit) {
    var doc by remember { mutableStateOf<MemoryDoc?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val co = rememberCoroutineScope()
    LaunchedEffect(project, file) {
        try { doc = source.readMemory(project, file) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = problem(e) }
    }
    val name = doc?.name?.ifBlank { null } ?: file.removeSuffix(".md")
    RcScreen(header = { TopBar(name, onBack = onBack) }) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Rc.gutter), verticalArrangement = Arrangement.spacedBy(Rc.space.m)) {
            error?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral)) }
            doc?.let { d ->
                TypeTag(d.type)
                Text(d.text, style = RcType.body13)
                Text("Claude Code reads this at the start of each session in this project.", style = RcType.small11_5.copy(color = Rc.faint))
                RcButton("Delete this memory", ButtonKind.Danger, Modifier.testTag("memory-delete")) { confirm = true }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, containerColor = Rc.raised,
        title = { Text("Delete “$name”?", style = RcType.sheet16) },
        text = { Text("Claude will stop knowing this. You can't undo it.", style = RcType.body13.copy(color = Rc.soft)) },
        confirmButton = { TextButton({
            confirm = false
            co.launch {
                try { source.deleteMemory(project, file); onBack() }
                catch (e: CancellationException) { throw e } catch (e: Exception) { error = problem(e) }
            }
        }) { Text("Delete memory", style = RcType.label13.copy(color = Rc.coral)) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel", style = RcType.label13) } },
    )
}
