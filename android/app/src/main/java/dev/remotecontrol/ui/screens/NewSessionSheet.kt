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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import dev.remotecontrol.ui.components.Segmented
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.File

private val ASK = listOf(AskBefore.everything to "Everything", AskBefore.risky to "Risky actions", AskBefore.nothing to "Nothing")

@Composable
fun NewSessionSheet(initialProject: String?, clis: List<CliInfo>, lastTool: String?, onDismiss: () -> Unit, onBrowse: () -> Unit, onStarted: (String) -> Unit) {
    var project by remember { mutableStateOf(initialProject) }
    var recent by remember { mutableStateOf<List<Project>>(emptyList()) }
    var ask by remember { mutableIntStateOf(1) }
    var task by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { Store.launch { recent = Store.listProjects() } }
    val tools = installedTools(clis)
    var toolId by remember(clis) { mutableStateOf(defaultTool(clis, lastTool)?.id) }
    val tool = tools.firstOrNull { it.id == toolId }
    val ready = tool?.ready() == true

    RcSheet(onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("New session", style = RcType.sheet16)
            Column {
                Text("Project", style = RcType.small11_5, modifier = Modifier.padding(bottom = 6.dp))
                Field(project?.let { File(it).name } ?: "Choose a folder", placeholder = project == null, onClick = onBrowse)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    recent.filter { it.path != project }.take(3).forEach { p -> Chip(p.name) { project = p.path } }
                    Chip("Browse", onClick = onBrowse)
                }
            }
            Column {
                Text("Tool", style = RcType.small11_5, modifier = Modifier.padding(bottom = 6.dp))
                when {
                    tools.isEmpty() -> Field("No coding tools found on your computer", placeholder = true, trailingDown = false)
                    tools.size == 1 -> Field(tools[0].name + (tools[0].version?.let { " $it" } ?: ""), trailingDown = false)
                    else -> Segmented(tools.map { it.name }, tools.indexOfFirst { it.id == toolId }.coerceAtLeast(0)) { toolId = tools[it].id }
                }
                if (tool != null && !ready) Text(
                    if (tool.id == "claude") "Run claude auth login on your laptop" else "Run ${tool.name} login on your laptop",
                    style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(top = 6.dp),
                )
            }
            Column {
                Text("Ask before", style = RcType.small11_5, modifier = Modifier.padding(bottom = 6.dp))
                Segmented(ASK.map { it.second }, ask) { ask = it }
            }
            BasicTextField(
                task, { task = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(12.dp),
                decorationBox = { inner -> if (task.isEmpty()) Text("Describe the task…", style = RcType.body13.copy(color = Rc.faint)); inner() },
            )
            Spacer(Modifier.height(2.dp))
            RcButton("Start session", modifier = Modifier.fillMaxWidth(), enabled = project != null && ready && !busy) {
                busy = true
                Store.launch {
                    try { onStarted(Store.newSession(project!!, task, ASK[ask].first, cli = tool!!.id).id) } finally { busy = false }
                }
            }
        }
    }
}
