package dev.remotecontrol.ui.screens.knowledge

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.knowledge.KnowledgeSource
import dev.remotecontrol.knowledge.NoteEditorState
import dev.remotecontrol.knowledge.SaveResult
import dev.remotecontrol.knowledge.StoreKnowledge
import dev.remotecontrol.model.AppState
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** What the phone says when the computer's copy changed under an edit (the daemon kept both). */
const val NOTE_CONFLICT_COPY = "This note was also changed on the computer. The other version is in the trash folder."

/**
 * The note editor (feature `notes`): title, a plain monospace Markdown field, `[[` suggestions, "Draft" (the AI writes
 * into the editor; nothing is saved until Save) and Save. [id] null = a new note in [project]. [onDone] gets the saved id, or null on Back.
 */
@Composable
fun NoteEditorScreen(
    state: AppState,
    project: String,
    id: String?,
    title: String?,
    onDone: (savedId: String?) -> Unit,
    source: KnowledgeSource = StoreKnowledge,
) {
    val mid = state.machine?.id
    val editor = remember(project, id) { NoteEditorState(source, project, id, title.orEmpty()) }
    editor.graph = KnowledgeCache.graph(mid)
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(editor) { editor.load() }
    LaunchedEffect(editor.message) { editor.message?.let { snack.showSnackbar(it); editor.message = null } }
    var confirmDiscard by remember { mutableStateOf(false) }
    fun back() { if (editor.dirty) confirmDiscard = true else onDone(null) }
    BackHandler { back() }

    var drafting by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    // The text field keeps its own value (cursor and IME state); an outside change (load, draft, picking a link) replaces it.
    var field by remember(editor) { mutableStateOf(TextFieldValue()) }
    if (field.text != editor.body) field = TextFieldValue(editor.body, TextRange(editor.cursor))

    fun save() {
        if (editor.busy) return
        scope.launch {
            when (val r = editor.save()) {
                is SaveResult.Error -> snack.showSnackbar(r.message)
                is SaveResult.Saved -> if (r.conflict) snack.showSnackbar(NOTE_CONFLICT_COPY) else onDone(r.id)
            }
        }
    }
    fun draft() {
        val p = prompt.trim()
        if (p.isEmpty() || editor.busy) return
        drafting = false; prompt = ""
        scope.launch { editor.draft(p) }
    }

    RcScreen(header = {
        TopBar(
            if (id == null) "New note" else "Edit note", onBack = { back() },
            actions = {
                BarText("Draft", !editor.busy, Modifier.testTag("note-draft")) { drafting = !drafting }
                BarText(if (editor.busy) "Working…" else "Save", !editor.busy, Modifier.testTag("note-save"), accent = true) { save() }
            },
        )
    }) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().padding(horizontal = Rc.gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Project: $project", style = RcType.body12_5.copy(color = Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("note-project"))
                Field(Modifier.testTag("note-title")) {
                    if (editor.title.isEmpty()) Text("Title", style = RcType.body13.copy(color = Rc.faint))
                    // an existing note's title changes through Rename on the Note screen, not here
                    BasicTextField(editor.title, { editor.title = it }, readOnly = !editor.titleEditable, singleLine = true, textStyle = RcType.head14, cursorBrush = SolidColor(Rc.accent), modifier = Modifier.fillMaxWidth().testTag("note-title-field"))
                }
                if (drafting) Field(Modifier.testTag("note-prompt")) {
                    if (prompt.isEmpty()) Text("What should this note say?", style = RcType.body13.copy(color = Rc.faint))
                    BasicTextField(
                        prompt, { prompt = it }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { draft() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken)) {
                    BasicTextField(
                        field, { v -> field = v; editor.body = v.text; editor.cursor = v.selection.end },
                        textStyle = RcType.mono11, cursorBrush = SolidColor(Rc.accent),
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp).testTag("note-body"),
                    )
                    if (field.text.isEmpty()) Text("Write in Markdown. Type [[ to link another note.", style = RcType.body13.copy(color = Rc.faint), modifier = Modifier.padding(12.dp))
                    val sug = editor.suggestions
                    if (sug.isNotEmpty()) Column(
                        Modifier.align(Alignment.TopStart).padding(8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Rc.raised2)
                            .border(1.dp, Rc.hair, RoundedCornerShape(12.dp)).testTag("note-suggestions"),
                    ) {
                        sug.forEach { s ->
                            Text(
                                s, style = RcType.body13, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth().clickable { editor.pick(s) }.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(12.dp))
        }
    }
    // a sheet, not an AlertDialog (which hangs Robolectric tests)
    if (confirmDiscard) RcSheet(
        { confirmDiscard = false }, title = "Discard changes?",
        actions = {
            RcButton("Keep editing", ButtonKind.Ghost, Modifier.weight(1f).testTag("note-keep-editing")) { confirmDiscard = false }
            RcButton("Discard", ButtonKind.Danger, Modifier.weight(1f).testTag("note-discard")) { confirmDiscard = false; onDone(null) }
        },
    ) {
        Text("What you changed in this note hasn't been saved.", style = RcType.body12_5.copy(color = Rc.soft))
    }
}

@Composable
private fun Field(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 11.dp)) { content() }
}

@Composable
private fun BarText(text: String, enabled: Boolean, modifier: Modifier = Modifier, accent: Boolean = false, onClick: () -> Unit) {
    Row(modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(text, style = RcType.label13.copy(color = if (!enabled) Rc.faint else if (accent) Rc.accentHi else Rc.soft))
    }
}
