package dev.remotecontrol.ui.screens.knowledge

import dev.remotecontrol.net.errorText
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.knowledge.NoteAction
import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.knowledge.StoreKnowledge
import dev.remotecontrol.knowledge.noteActions
import dev.remotecontrol.knowledge.resolveNoteLink
import dev.remotecontrol.knowledge.safeTitle
import dev.remotecontrol.knowledge.stripFrontMatter
import dev.remotecontrol.knowledge.wikiToMarkdown
import dev.remotecontrol.md.LocalNoteOpener
import dev.remotecontrol.md.MarkdownView
import dev.remotecontrol.model.NoteDoc
import dev.remotecontrol.model.NotesProject
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.GroupItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import dev.remotecontrol.knowledge.around
import dev.remotecontrol.knowledge.askPrompt
import dev.remotecontrol.knowledge.findByLabel
import dev.remotecontrol.knowledge.linksOf
import dev.remotecontrol.knowledge.noteDate
import dev.remotecontrol.knowledge.noteGroups
import dev.remotecontrol.knowledge.projectsIn
import dev.remotecontrol.knowledge.typeLabel
import dev.remotecontrol.knowledge.wikiSegments
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.KGraph
import dev.remotecontrol.model.KNode
import dev.remotecontrol.model.KType
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.ui.components.ActionBar
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** A live session working in the note's folder, whose Files tab can open the note's file. */
fun fileSession(state: AppState, n: KNode): String? {
    val cwd = n.cwd?.trimEnd('/') ?: return null
    if (n.path == null) return null
    return state.sessions.values.map { it.summary }
        .filter { it.cwd.trimEnd('/') == cwd && it.state != SessionState.ended }
        .maxByOrNull { it.updatedAt }?.id
}

/** The main button of a note, by type: Open chat · Open file · Open design (null = none fits). */
internal fun primaryAction(state: AppState, n: KNode): String? = when {
    n.type == KType.CHAT && n.sessionId != null -> "Open chat"
    n.type == KType.DESIGN && (n.artifactId != null || n.boardId != null) -> "Open design"
    n.path != null && fileSession(state, n) != null -> "Open file"
    else -> null
}

/**
 * One note: the graph around it (two links out) on top; below, type and date, title, the summary with tappable
 * `[[links]]`, its connections grouped by type, and actions (open the chat / file / design, or ask about it).
 */
@Composable
fun NoteScreen(
    g: KGraph,
    note: KNode,
    state: AppState,
    actions: NoteActions,
    onBack: () -> Unit,
    onOpenNote: (String) -> Unit,
    onEverything: (String) -> Unit,
    /** Written-note features (the `notes` feature): body, Edit / Rename / Delete / Keep as mine / Create this note. */
    notesOn: Boolean = false,
    source: KnowledgeSource = StoreKnowledge,
    /** The computer's note projects, and the project the tab is scoped to (null = all), for "Keep as my note". */
    projects: List<NotesProject> = emptyList(),
    scopeProject: String? = null,
    /** Open the editor: [id] null = a new note, [title] pre-fills it. */
    onEdit: (project: String, id: String?, title: String?) -> Unit = { _, _, _ -> },
    /** After a rename / delete / keep: refresh the graph, then show [open] (the note's new id), or go back when null. */
    onChanged: suspend (open: String?) -> Unit = {},
) {
    val local = remember(g, note.id) { around(g, note.id, 2) }
    val view = rememberGraphViewState(local)
    androidx.compose.runtime.LaunchedEffect(view) { view.fitMaxZoom = 1.15f }
    val groups = remember(g, note) { noteGroups(g, note) }
    var menu by remember { mutableStateOf(false) }
    val primary = primaryAction(state, note)
    val scope = rememberCoroutineScope()
    val noteActs = noteActions(note, notesOn)
    // the first note action takes the button when the note has no "Open …" button; the others go in the menu
    val bar = if (primary == null) noteActs.firstOrNull { it == NoteAction.Edit || it == NoteAction.CreateThis || it == NoteAction.KeepAsMine } else null
    val project = note.project ?: note.id.removePrefix("ghost:").substringBefore('/')
    var sheet by remember(note.id) { mutableStateOf<NoteAction?>(null) }
    // (note id the message is about, text): shown only while that note is open
    var status by remember { mutableStateOf<Pair<String, String>?>(null) }
    var failure by remember(note.id) { mutableStateOf<String?>(null) }
    var busy by remember(note.id) { mutableStateOf(false) }
    // a written note's text, read from the computer (the graph only holds a summary)
    var doc by remember(note.id) { mutableStateOf<NoteDoc?>(null) }
    var docFailed by remember(note.id) { mutableStateOf(false) }
    val writtenNote = notesOn && note.type == KType.NOTE && !note.ghost
    LaunchedEffect(note.id, note.updatedAt, writtenNote) {
        if (!writtenNote) return@LaunchedEffect
        try { doc = source.readNote(note.id); docFailed = false } catch (e: CancellationException) { throw e } catch (e: Exception) { docFailed = true }
    }
    fun run(failed: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true; failure = null
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) { failure = errorText(failed, e) }
            busy = false
        }
    }
    fun perform(a: NoteAction) {
        when (a) {
            NoteAction.Edit -> onEdit(project, note.id, null)
            NoteAction.CreateThis -> onEdit(project, null, note.label)
            NoteAction.Rename, NoteAction.Delete -> sheet = a
            NoteAction.KeepAsMine -> {
                // a topic, or a decision with no project, needs one: the scope's, else the user picks
                val needsProject = note.type == KType.TOPIC || (note.type == KType.DECISION && note.project == null)
                if (needsProject && scopeProject == null) sheet = a
                else run("Couldn't keep the note") { onChanged(source.keepNote(note.id, if (needsProject) scopeProject else null)) }
            }
        }
    }
    RcScreen(
        header = {
            TopBar("Note", onBack = onBack) {
                Box {
                    IconBtn(R.drawable.ic_more, "More", { menu = true }, Modifier.testTag("note-more"))
                    DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                        DropdownMenuItem({ Text("Show in the whole graph", style = RcType.body13) }, { menu = false; onEverything(note.id) })
                        noteActs.filter { it != bar }.forEach { a ->
                            DropdownMenuItem(
                                { Text(actionLabel(a), style = RcType.body13.copy(color = if (a == NoteAction.Delete) Rc.coral else Rc.text)) },
                                { menu = false; perform(a) }, modifier = Modifier.testTag("note-menu-${a.name}"),
                            )
                        }
                    }
                }
            }
        },
        bottom = {
            ActionBar {
                RcButton("Ask about this", ButtonKind.Ghost, Modifier.weight(1f).testTag("note-ask")) {
                    actions.ask(note, askPrompt(note, linksOf(g, note.id).map { it.first }))
                }
                if (bar != null) RcButton(actionLabel(bar), modifier = Modifier.weight(1f).testTag("note-action-${bar.name}"), enabled = !busy) { perform(bar) }
                if (primary != null) RcButton(primary, modifier = Modifier.weight(1f).testTag("note-primary")) {
                    when (primary) {
                        "Open chat" -> actions.openChat(note)
                        "Open design" -> actions.openDesign(note)
                        else -> fileSession(state, note)?.let { actions.openFile(note, it) }
                    }
                }
            }
        },
    ) {
        Box(Modifier.fillMaxWidth().height(260.dp).testTag("note-graph")) {
            GraphView(view, selected = note.id, onTap = { id -> if (id != null && id != note.id) onOpenNote(id) }, description = "Notes around ${note.label}")
            OverlaySwitch(listOf("Everything", "Around a note"), 1, Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) { if (it == 0) onEverything(note.id) }
        }
        Column(
            // shape drawn as a background, not a clip: a top-only rounded clip hit-tests as a path and drops taps (see RcSheet)
            Modifier.weight(1f).fillMaxWidth().background(Rc.raised, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .verticalScroll(rememberScrollState()).padding(horizontal = Rc.gutter).padding(top = 8.dp, bottom = 16.dp),
        ) {
            Box(Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Rc.hair))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TypeDot(note.type)
                SmallCaps(listOfNotNull(typeLabel(note.type), noteDate(note.updatedAt.ifBlank { note.createdAt }), note.project).joinToString(" · "))
            }
            Text(note.label, style = RcType.title22.copy(fontSize = RcType.title22.fontSize * 0.91f), modifier = Modifier.padding(top = 6.dp, bottom = 8.dp).testTag("note-title"))
            val written = doc
            when {
                note.ghost -> Text(
                    "No note called “${note.label}” exists yet. Something links to it, so rc shows it as a placeholder.",
                    style = RcType.body13.copy(color = Rc.soft), modifier = Modifier.testTag("note-ghost"),
                )
                written != null -> CompositionLocalProvider(LocalNoteOpener provides { t -> resolveNoteLink(g, t, note.project)?.let { onOpenNote(it.id) } }) {
                    val shown = remember(written.body) { stripFrontMatter(written.body) }
                    if (shown.isNotBlank()) Box(Modifier.testTag("note-body")) { MarkdownView(wikiToMarkdown(shown), color = Rc.soft) }
                    else Text("This note is empty.", style = RcType.body13.copy(color = Rc.faint))
                }
                else -> note.summary?.takeIf { it.isNotBlank() }?.let { s -> Summary(s, g, onOpenNote) }
            }
            if (docFailed) Text("Couldn't open the full note. Showing its summary.", style = RcType.body12_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 6.dp))
            status?.takeIf { it.first == note.id }?.let { Text(it.second, style = RcType.body12_5.copy(color = Rc.mint), modifier = Modifier.padding(top = 8.dp).testTag("note-status")) }
            failure?.let { Text(it, style = RcType.body12_5.copy(color = Rc.coral), modifier = Modifier.padding(top = 8.dp).testTag("note-failure")) }
            note.path?.let { p -> Text(p, style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.padding(top = 8.dp)) }
            if (note.symbols.isNotEmpty()) {
                SmallCaps("Declares", Modifier.padding(top = 16.dp, bottom = 6.dp))
                Text(note.symbols.joinToString("  "), style = RcType.mono10.copy(color = Rc.soft))
            }
            groups.forEach { grp ->
                SmallCaps(grp.title, Modifier.padding(top = 16.dp, bottom = 2.dp))
                grp.nodes.forEachIndexed { i, n -> LinkRow(n, last = i == grp.nodes.lastIndex) { onOpenNote(n.id) } }
            }
            if (groups.isEmpty()) Text("Not linked to anything yet.", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.padding(top = 16.dp))
            Spacer(Modifier.height(8.dp))
        }
    }
    when (sheet) {
        NoteAction.Rename -> RenameSheet(note.label, onDismiss = { sheet = null }) { title ->
            sheet = null
            run("Couldn't rename the note") {
                val r = source.renameNote(note.id, title)
                val text = when (r.relinked) { 0 -> "Renamed."; 1 -> "Renamed. 1 link in another note now points here."; else -> "Renamed. ${r.relinked} links in other notes now point here." }
                status = r.id to text
                onChanged(r.id)
            }
        }
        NoteAction.Delete -> RcSheet(
            { sheet = null }, title = "Delete note?",
            actions = {
                RcButton("Cancel", ButtonKind.Ghost, Modifier.weight(1f).testTag("note-delete-cancel")) { sheet = null }
                RcButton("Delete", ButtonKind.Danger, Modifier.weight(1f).testTag("note-delete-confirm")) { sheet = null; run("Couldn't delete the note") { source.deleteNote(note.id); onChanged(null) } }
            },
        ) { Text("Delete “${note.label}”? It moves to the trash folder.", style = RcType.body13.copy(color = Rc.soft), modifier = Modifier.testTag("note-delete-text")) }
        NoteAction.KeepAsMine -> RcSheet({ sheet = null }, title = "Keep in which project?") {
            val names = (projects.map { it.name } + projectsIn(g)).distinct().sortedBy { it.lowercase() }
            if (names.isEmpty()) Text("No projects yet. Make a personal project from the scope menu first.", style = RcType.body13.copy(color = Rc.faint))
            names.forEachIndexed { i, name ->
                GroupItem(name, divider = i > 0, onClick = { sheet = null; run("Couldn't keep the note") { onChanged(source.keepNote(note.id, name)) } }, modifier = Modifier.testTag("note-keep-$name"))
            }
        }
        else -> {}
    }
}

private fun actionLabel(a: NoteAction) = when (a) {
    NoteAction.Edit -> "Edit"
    NoteAction.Rename -> "Rename"
    NoteAction.Delete -> "Delete"
    NoteAction.KeepAsMine -> "Keep as my note"
    NoteAction.CreateThis -> "Create this note"
}

/** Asks for the new title; warns when it can't be used as a file name as typed. */
@Composable
private fun RenameSheet(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var title by remember { mutableStateOf(current) }
    val t = title.trim()
    val safe = safeTitle(t)
    RcSheet(onDismiss, title = "Rename note", actions = {
        RcButton("Rename", modifier = Modifier.weight(1f).testTag("note-rename-confirm"), enabled = t.isNotEmpty() && t != current) { onRename(t) }
    }) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 11.dp)) {
            BasicTextField(title, { title = it }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("note-rename-field"))
        }
        Text(
            if (t.isNotEmpty() && safe != t) "It will be named “$safe”: some characters can't be in a file name." else "Links to this note in your other notes are updated.",
            style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** The summary, with `[[links]]` in the accent colour; tapping one opens that note (when it exists). */
@Composable
private fun Summary(text: String, g: KGraph, onOpen: (String) -> Unit) {
    val hi = Rc.accentHi
    val t = remember(text, g, hi) {
        buildAnnotatedString {
            wikiSegments(text).forEach { s ->
                val target = if (s.link) findByLabel(g, s.text) else null
                when {
                    target != null -> withLink(LinkAnnotation.Clickable("note:${target.id}", TextLinkStyles(SpanStyle(color = hi))) { onOpen(target.id) }) { append(s.text) }
                    s.link -> withStyle(SpanStyle(color = hi)) { append(s.text) }
                    else -> append(s.text)
                }
            }
        }
    }
    Text(t, style = RcType.body13.copy(color = Rc.soft), modifier = Modifier.testTag("note-summary"))
}

@Composable
private fun LinkRow(n: KNode, last: Boolean, onClick: () -> Unit) {
    val hair = Rc.hair
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .drawBehind { if (!last) drawLine(hair, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            .padding(vertical = 9.dp).testTag("note-link-${n.id}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TypeDot(n.type)
        Column(Modifier.weight(1f)) {
            Text(n.label, style = RcType.label13, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(typeLabel(n.type), n.project).joinToString(" · "), style = RcType.body12_5.copy(color = Rc.soft, fontSize = RcType.body12_5.fontSize * 0.96f))
        }
    }
}
