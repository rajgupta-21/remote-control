package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import dev.remotecontrol.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.CliInfo
import dev.remotecontrol.model.Project
import dev.remotecontrol.model.defaultTool
import dev.remotecontrol.model.installedTools
import dev.remotecontrol.model.ready
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.Field
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import androidx.compose.foundation.selection.toggleable
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.File

data class NewSessionArgs(val cwd: String, val task: String, val ask: AskBefore, val cli: String, val attachments: List<dev.remotecontrol.model.OutAttachment>, val worktree: Boolean, val title: String = "")

private val ASK = listOf(AskBefore.everything to "Everything", AskBefore.risky to "Risky actions", AskBefore.nothing to "Nothing")

@Composable
private fun Label(text: String) = Text(text, style = RcType.small11_5, modifier = Modifier.padding(bottom = 6.dp))

@Composable
fun NewSessionSheet(
    initialProject: String?,
    clis: List<CliInfo>,
    lastTool: String?,
    defaultAsk: AskBefore,
    onDismiss: () -> Unit,
    onBrowse: () -> Unit,
    onStarted: (String) -> Unit,
    initialTask: String = "",
    start: suspend (NewSessionArgs) -> String = { a -> Store.newSession(a.cwd, a.task, a.ask, cli = a.cli, attachments = a.attachments, worktree = a.worktree, title = a.title).id },
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var project by rememberSaveable { mutableStateOf(initialProject) }
    var recent by remember { mutableStateOf<List<Project>>(emptyList()) }
    var worktree by rememberSaveable { mutableStateOf(false) }
    var ask by rememberSaveable { mutableIntStateOf(ASK.indexOfFirst { it.first == defaultAsk }.coerceAtLeast(0)) }
    var task by rememberSaveable { mutableStateOf(initialTask) }
    var name by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val photos = Store.newSessionPhotos // kept in the Store so a rotation doesn't drop picked photos
    LaunchedEffect(Unit) { Store.launch("Couldn't load your recent projects") { recent = Store.listProjects() } }
    val tools = installedTools(clis)
    var toolId by remember(clis) { mutableStateOf(defaultTool(clis, lastTool)?.id) }
    val tool = tools.firstOrNull { it.id == toolId }
    val ready = tool?.ready() == true
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@rememberLauncherForActivityResult
        dev.remotecontrol.ui.screens.session.encodeImageForPrompt(bytes)?.let { photos += dev.remotecontrol.ui.components.AttachmentPreview("photo ${photos.size + 1}", image = true) to it }
    }

    RcSheet(
        onDismiss = onDismiss,
        title = "New session",
        actions = {
            RcButton("Start session", modifier = Modifier.weight(1f).testTag("start-session"), enabled = project != null && ready && !busy) {
                busy = true
                Store.launch("Couldn't start the session") {
                    try {
                        onStarted(start(NewSessionArgs(project!!, task, ASK[ask].first, tool!!.id, photos.map { it.second }, worktree, name)))
                        photos.clear()
                    } finally { busy = false }
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column {
                Label("Project")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    project?.let { Chip(File(it).name, icon = R.drawable.ic_folder, selected = true) {} }
                    recent.filter { it.path != project }.take(4).forEach { p -> Chip(p.name) { project = p.path } }
                    Chip(if (project == null) "Choose a folder" else "Browse", icon = R.drawable.ic_search, onClick = onBrowse)
                }
            }
            Column {
                Label("Tool")
                when {
                    tools.isEmpty() -> Field("No coding tools found on your computer", placeholder = true, trailingDown = false)
                    tools.size == 1 -> Field(tools[0].name + (tools[0].version?.let { " $it" } ?: ""), trailingDown = false)
                    else -> Segmented(tools.map { it.name }, tools.indexOfFirst { it.id == toolId }.coerceAtLeast(0)) { toolId = tools[it].id }
                }
                if (tool != null && !ready) Text(
                    if (tool.id == "claude") "Run claude auth login on your computer" else "Run ${tool.name} login on your computer",
                    style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(top = 6.dp),
                )
            }
            Row(Modifier.testTag("worktree-switch").toggleable(worktree) { worktree = it }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Separate worktree", style = RcType.body13)
                    Text("Work on its own branch; merge or delete when you end it", style = RcType.small11_5)
                }
                RcSwitch(worktree) { worktree = it }
            }
            Column {
                Label("Ask before")
                Segmented(ASK.map { it.second }, ask) { ask = it }
            }
            Column {
                Label("Name")
                BasicTextField(
                    name, { name = it.replace('\n', ' ') }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("session-name").clip(RoundedCornerShape(14.dp)).background(Rc.sunken).padding(12.dp),
                    decorationBox = { inner -> if (name.isEmpty()) Text("Optional — e.g. Fix login bug", style = RcType.body13.copy(color = Rc.faint)); inner() },
                )
            }
            Column {
                Label("Task")
                BasicTextField(
                    task, { task = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), minLines = 3, maxLines = 8,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rc.sunken).padding(12.dp),
                    decorationBox = { inner -> if (task.isEmpty()) Text("Optional — first message to the agent…", style = RcType.body13.copy(color = Rc.faint)); inner() },
                )
                Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("Photo", icon = R.drawable.ic_image) { pick.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    photos.forEachIndexed { i, (p, _) -> Chip(p.label, icon = R.drawable.ic_x, selected = true) { photos.removeAt(i) } }
                }
            }
        }
    }
}
