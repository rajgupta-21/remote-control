package dev.remotecontrol.ui.screens.knowledge

import dev.remotecontrol.net.plainText
import dev.remotecontrol.net.reasonOf
import dev.remotecontrol.net.errorText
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.knowledge.StoreKnowledge
import dev.remotecontrol.knowledge.settingsPatch
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KJobState
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.KUpdate
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the AI can and can't do in a personal notes project (shown under the vault settings). */
const val PERSONAL_PROJECTS_COPY =
    "The AI can read these notes. rc blocks its note tools from changing them, and blocks file edits it asks permission for. In 'Accept edits' or 'Bypass permissions' mode, file edits are not blocked."

/** "When to update" choices, in the mockup's order. */
internal val UPDATE_CHOICES = listOf(KUpdate.AFTER_CHAT to "After each chat", KUpdate.DAILY to "Daily", KUpdate.MANUAL to "When I ask")

/**
 * Settings → Knowledge graph (mockup screen 1): the master switch, what goes in, when to update, memory for new
 * sessions, the Obsidian vault, counts, Rebuild now and Delete graph (with a named confirmation).
 * Every change is sent at once as a partial patch; the screen shows what the computer answers.
 */
@Composable
fun KnowledgeSettingsScreen(state: AppState, onBack: () -> Unit, source: KnowledgeSource = StoreKnowledge, pollMs: Long = JOB_POLL_MS) {
    val online = state.conn is Conn.Online
    val mid = state.machine?.id
    var settings by remember(mid) { mutableStateOf(KnowledgeCache.get(mid)) }
    var graph by remember(mid) { mutableStateOf(KnowledgeCache.graph(mid)) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloads by remember { mutableIntStateOf(0) }
    var rebuild by remember { mutableStateOf<String?>(null) } // status line of a rebuild
    var rebuilding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editVault by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val notesOn = state.machine?.has(Feature.NOTES) == true
    val reposOn = state.machine?.has(Feature.CODE_MAP) == true

    suspend fun refreshGraph() {
        val g = runCatching { source.graph(notes = notesOn, repos = reposOn) }.getOrNull() ?: return
        graph = g; mid?.let { KnowledgeCache.putGraph(it, g) }
    }
    LaunchedEffect(mid, online, reloads) {
        if (!online) return@LaunchedEffect
        try {
            val s = source.settings()
            settings = s; mid?.let { KnowledgeCache.put(it, s) }; loadError = null
            if (s.enabled) refreshGraph()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { if (settings == null) loadError = reasonOf(e) }
    }

    /** Show the change at once, send only what changed, then show what the computer kept (or undo on failure). */
    fun change(next: KSettings) {
        val before = settings ?: return
        val patch = settingsPatch(before, next)
        if (patch.isEmpty()) return
        settings = next; error = null
        scope.launch {
            try {
                val s = source.setSettings(patch)
                settings = s; mid?.let { KnowledgeCache.put(it, s) }
                if (s.enabled && !before.enabled) refreshGraph()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                settings = before; error = errorText("Couldn't save that", e)
            }
        }
    }

    RcScreen(header = { TopBar("Knowledge graph", onBack = onBack) }) {
        val s = settings
        if (s == null) {
            when {
                !online -> ErrorState("Not connected", "Connect to your computer to change its knowledge graph.")
                loadError != null -> ErrorState("Couldn't load the settings", loadError!!, primary = ErrorAction("Try again") { loadError = null; reloads++ })
                else -> Text("Loading…", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.padding(Rc.gutter))
            }
            return@RcScreen
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 4.dp)) {
            Group {
                Toggle("Build a knowledge graph", "Turns chats, code and designs into linked notes", s.enabled, "kset-enabled") { change(s.copy(enabled = it)) }
            }
            Label("What goes in")
            Group {
                Toggle("Chats", "Ideas, decisions and bugs from each session", s.chats, "kset-chats") { change(s.copy(chats = it)) }
                Toggle("Code structure (AST)", "Files, their imports and top-level functions", s.code, "kset-code", divider = true) { change(s.copy(code = it)) }
                Toggle("Designs & boards", "Screens and the flows between them", s.designs, "kset-designs", divider = true) { change(s.copy(designs = it)) }
                Toggle("Project notes", "CLAUDE.md, README and docs/", s.projectNotes, "kset-notes", divider = true) { change(s.copy(projectNotes = it)) }
            }
            Label("When to update")
            Box(Modifier.padding(horizontal = Rc.gutter).testTag("kset-update")) {
                Segmented(UPDATE_CHOICES.map { it.second }, UPDATE_CHOICES.indexOfFirst { it.first == s.update }.coerceAtLeast(0)) { change(s.copy(update = UPDATE_CHOICES[it].first)) }
            }
            Label("Use it")
            Group {
                Toggle("Give new sessions memory", "Claude starts with the notes related to your request", s.memory, "kset-memory") { change(s.copy(memory = it)) }
                if (notesOn) {
                    // Written notes always live in this folder; the switch only controls exporting rc's extracted notes next to them.
                    GroupItem(
                        "Notes folder", subtitle = s.vault.path, subtitleMono = true, divider = true, titleColor = Rc.text,
                        trailing = { Text("Change", style = RcType.label13.copy(color = Rc.accentHi)) }, onClick = { editVault = true },
                        modifier = Modifier.testTag("kset-vault-path"),
                    )
                    Toggle("Also export rc's notes to the vault", "Extracted notes as Markdown with [[links]] in ${s.vault.path}/_rc", s.vault.enabled, "kset-vault", divider = true) {
                        change(s.copy(vault = s.vault.copy(enabled = it)))
                    }
                } else {
                    Toggle("Keep an Obsidian vault", "Markdown notes with [[links]] in ${s.vault.path}", s.vault.enabled, "kset-vault", divider = true) {
                        change(s.copy(vault = s.vault.copy(enabled = it)))
                    }
                    if (s.vault.enabled) GroupItem(
                        "Vault folder", subtitle = s.vault.path, subtitleMono = true, divider = true, titleColor = Rc.text,
                        trailing = { Text("Change", style = RcType.label13.copy(color = Rc.accentHi)) }, onClick = { editVault = true },
                        modifier = Modifier.testTag("kset-vault-path"),
                    )
                }
            }
            if (notesOn) Text(PERSONAL_PROJECTS_COPY, style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(horizontal = Rc.gutter + 2.dp).padding(top = 8.dp).testTag("kset-personal-copy"))
            error?.let { Text(it, style = RcType.body12_5.copy(color = Rc.coral), modifier = Modifier.padding(horizontal = Rc.gutter).padding(top = 8.dp).testTag("kset-error")) }
            val g = graph ?: KGraph()
            Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat(g.nodes.size, "notes", Modifier.weight(1f))
                Stat(g.edges.size, "links", Modifier.weight(1f))
                Stat(g.nodes.count { it.type == KType.CHAT }, "chats", Modifier.weight(1f))
            }
            Text(
                "Built and stored on your computer. Extracting ideas from chats uses Claude, so it counts toward your usage.",
                style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(horizontal = Rc.gutter + 2.dp).padding(top = 12.dp),
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter).padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RcButton(if (rebuilding) "Rebuilding…" else "Rebuild now", ButtonKind.Ghost, Modifier.weight(1f).testTag("kset-rebuild"), enabled = s.enabled && !rebuilding) {
                    rebuilding = true; rebuild = "Starting…"
                    scope.launch {
                        try {
                            val id = source.rebuild()
                            while (true) {
                                val j = source.job(id)
                                rebuild = j.steps.lastOrNull { it.state == "running" }?.label ?: j.steps.lastOrNull()?.label ?: "Working…"
                                if (j.state != KJobState.RUNNING) {
                                    rebuild = when (j.state) { KJobState.FAILED -> "Couldn't rebuild the graph. ${plainText(j.error)}"; else -> null }
                                    break
                                }
                                delay(pollMs)
                            }
                            refreshGraph()
                        } catch (e: CancellationException) { throw e } catch (e: Exception) { rebuild = errorText("Couldn't rebuild the graph", e) }
                        finally { rebuilding = false }
                    }
                }
                RcButton("Delete graph", ButtonKind.Danger, Modifier.weight(1f).testTag("kset-delete"), enabled = g.nodes.isNotEmpty()) { confirmDelete = true }
            }
            rebuild?.let { Text(it, style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(horizontal = Rc.gutter + 2.dp).padding(top = 8.dp).testTag("kset-rebuild-status")) }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDelete) {
        val g = graph ?: KGraph()
        AlertDialog(
            onDismissRequest = { confirmDelete = false }, containerColor = Rc.raised,
            title = { Text("Delete the knowledge graph?", style = RcType.sheet16) },
            text = {
                Text(
                    "This removes ${g.nodes.size} notes and ${g.edges.size} links from your computer. Chats, code and designs aren't touched, and Obsidian vault files stay.",
                    style = RcType.body12_5.copy(color = Rc.soft),
                )
            },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    scope.launch {
                        try { source.delete(); graph = KGraph(); mid?.let { KnowledgeCache.putGraph(it, KGraph()) } }
                        catch (e: CancellationException) { throw e } catch (e: Exception) { error = errorText("Couldn't delete the graph", e) }
                    }
                }, modifier = Modifier.testTag("kset-delete-confirm")) { Text("Delete graph", style = RcType.label13.copy(color = Rc.coral)) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel", style = RcType.label13) } },
        )
    }
    if (editVault) settings?.let { s ->
        VaultPathSheet(s.vault.path, notesOn, onDismiss = { editVault = false }) { path -> editVault = false; change(s.copy(vault = s.vault.copy(path = path))) }
    }
}

@Composable
private fun Label(text: String) = SmallCaps(text, Modifier.padding(start = Rc.gutter + 2.dp, top = 18.dp, bottom = 6.dp))

@Composable
private fun Toggle(title: String, subtitle: String, on: Boolean, tag: String, divider: Boolean = false, onChange: (Boolean) -> Unit) =
    GroupItem(title, subtitle = subtitle, subtitleLines = 2, divider = divider, modifier = Modifier.testTag(tag), onClick = { onChange(!on) }, trailing = { RcSwitch(on, onChange) })

@Composable
private fun Stat(value: Int, label: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(10.dp)) {
        Text("$value", style = RcType.head14.copy(fontSize = RcType.head14.fontSize * 1.2f))
        Text(label, style = RcType.small11_5)
    }
}

@Composable
private fun VaultPathSheet(current: String, notes: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var path by rememberSaveable { mutableStateOf(current) }
    val problem = if (path.isBlank()) "Give a folder." else null
    RcSheet(onDismiss, title = if (notes) "Notes folder" else "Vault folder", actions = {
        RcButton("Save folder", modifier = Modifier.weight(1f).testTag("kvault-save"), enabled = problem == null) { onSave(path.trim()) }
    }) {
        Text("Folder", style = RcType.small11_5, modifier = Modifier.padding(bottom = 6.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 11.dp)) {
            BasicTextField(path, { path = it }, singleLine = true, textStyle = RcType.mono11, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("kvault-field"))
        }
        Text(
            if (notes) "Must be inside your home folder on the computer, e.g. ~/rc-knowledge. Your notes are Markdown files here, one folder per project."
            else "Must be inside your home folder on the computer, e.g. ~/rc-knowledge. rc only changes the files it wrote there.", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 8.dp))
    }
}
