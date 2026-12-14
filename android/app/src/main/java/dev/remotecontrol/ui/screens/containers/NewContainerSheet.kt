package dev.remotecontrol.ui.screens.containers

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.ContainerTemplate
import dev.remotecontrol.model.PortFreeReply
import dev.remotecontrol.model.Project
import dev.remotecontrol.state.CreateForm
import dev.remotecontrol.state.createProblem
import dev.remotecontrol.state.defaultName
import dev.remotecontrol.state.parsePort
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RcSwitch
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shown until `containerTemplates` answers, and if it fails: the same list the daemon documents. */
private val FALLBACK_TEMPLATES = listOf(
    ContainerTemplate("postgres", "Postgres", "postgres:17", 5432, "/var/lib/postgresql/data", true),
    ContainerTemplate("redis", "Redis", "redis:7", 6379, "/data", false),
    ContainerTemplate("mysql", "MySQL", "mysql:8", 3306, "/var/lib/mysql", true),
    ContainerTemplate("mongo", "MongoDB", "mongo:8", 27017, "/data/db", true),
    ContainerTemplate("custom", "Custom"),
    ContainerTemplate("compose", "Compose file"),
)

/** What the tile's second line says. */
private fun tileHint(t: ContainerTemplate) = when (t.id) { "custom" -> "any image"; "compose" -> "from a project"; else -> t.image.orEmpty() }

/**
 * New container: pick a template, name, a port on this computer (checked live), the project, "Keep data" and
 * "Reachable from other devices" (off: 127.0.0.1 only). The password is made by the computer. "Show the command" asks the
 * daemon for the exact command (a dry run), so what is shown is what runs. Start returns a job id ([onStarted]).
 */
@Composable
fun NewContainerSheet(source: ContainersSource, initialProject: String?, onDismiss: () -> Unit, onStarted: (jobId: String) -> Unit) {
    val scope = rememberCoroutineScope()
    var templates by remember { mutableStateOf(FALLBACK_TEMPLATES) }
    var projects by remember { mutableStateOf<List<Project>>(emptyList()) }
    var template by remember { mutableStateOf(FALLBACK_TEMPLATES.first()) }
    var project by remember { mutableStateOf(initialProject) }
    var name by remember { mutableStateOf(defaultName(initialProject, template.id)) }
    var nameEdited by remember { mutableStateOf(false) }
    var portText by remember { mutableStateOf(template.port?.toString().orEmpty()) }
    var portEdited by remember { mutableStateOf(false) }
    var free by remember { mutableStateOf<PortFreeReply?>(null) }
    var keepData by remember { mutableStateOf(true) }
    var reachable by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf("") }
    var containerPort by remember { mutableStateOf("") }
    var dataPath by remember { mutableStateOf("") }
    val env = remember { mutableStateListOf<Pair<String, String>>() }
    var files by remember { mutableStateOf<List<String>?>(null) }
    var composeFile by remember { mutableStateOf<String?>(null) }
    var showCmd by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf<String?>(null) }
    var cmdError by remember { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runCatching { source.templates() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { t -> templates = t; template = t.firstOrNull { it.id == template.id } ?: t.first() }
        runCatching { source.projects() }.getOrNull()?.let { p -> projects = p; if (project == null) project = p.firstOrNull()?.path }
    }
    // Name and port follow the template and project until the user types their own.
    LaunchedEffect(template.id, project) {
        if (!nameEdited) name = defaultName(project, template.id)
        if (!portEdited) portText = template.port?.toString() ?: if (template.id == "custom") "8080" else ""
    }
    val isCompose = template.id == "compose"
    LaunchedEffect(project, isCompose) {
        if (!isCompose) return@LaunchedEffect
        files = null; composeFile = null
        val p = project ?: return@LaunchedEffect
        files = runCatching { source.composeFiles(p) }.getOrElse { emptyList() }
        composeFile = files?.firstOrNull()
    }
    val port = parsePort(portText)
    // Free-port check, a moment after typing stops.
    LaunchedEffect(port, isCompose) {
        free = null
        if (port == null || isCompose) return@LaunchedEffect
        delay(350)
        free = runCatching { source.portFree(port) }.getOrNull()
    }
    val form = CreateForm(
        template = template.id, name = name, hostPort = port, cwd = project, keepData = keepData, reachable = reachable,
        image = image, containerPort = parsePort(containerPort), dataPath = dataPath, env = env.toList(), composeFile = composeFile,
    )
    val problem = createProblem(form)
    LaunchedEffect(showCmd, form) {
        if (!showCmd) return@LaunchedEffect
        command = null; cmdError = null
        if (problem != null) { cmdError = problem; return@LaunchedEffect }
        delay(300)
        try { command = source.preview(form) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { cmdError = e.message }
    }

    RcSheet(onDismiss = onDismiss, title = "New container", actions = {
        RcButton(
            if (starting) "Starting…" else if (isCompose) "Start compose project" else "Start container",
            modifier = Modifier.weight(1f).testTag("start-container"), enabled = problem == null && !starting,
        ) {
            starting = true; error = null
            scope.launch {
                try { onStarted(source.create(form)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = e.message ?: "Couldn't start it" } finally { starting = false }
            }
        }
    }) {
        Text("Runs on this computer. Pick a starting point.", style = RcType.body12_5.copy(color = Rc.soft))
        Spacer(Modifier.height(8.dp))
        templates.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { t ->
                    val on = t.id == template.id
                    Column(
                        Modifier.weight(1f).heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Rc.accentWash else Rc.sunken)
                            .border(1.dp, if (on) Rc.accent else Rc.hair, RoundedCornerShape(12.dp)).clickable { template = t }.padding(10.dp).testTag("tpl-${t.id}"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(t.label, style = RcType.label13, maxLines = 1)
                        Text(tileHint(t), style = RcType.small11_5, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (isCompose) {
            Labelled("Project") { ProjectPicker(projects, project) { project = it } }
            Labelled("Compose file") {
                val f = files
                when {
                    project == null -> Hint("Choose a project first.")
                    f == null -> Hint("Looking for compose files…")
                    f.isEmpty() -> Hint("No compose files in this project (docker-compose.yml or compose.yaml).")
                    else -> Picker(composeFile ?: "", f) { composeFile = it }
                }
            }
        } else {
            Labelled("Name") { Input(name, { name = it; nameEdited = true }, fieldModifier = Modifier.testTag("ct-name")) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    Labelled("Port on this computer") {
                        Input(portText, { portText = it.filter(Char::isDigit).take(5); portEdited = true }, keyboard = KeyboardType.Number, fieldModifier = Modifier.testTag("ct-port")) {
                            val fr = free
                            when {
                                port == null -> Text("1–65535", style = RcType.small11_5.copy(color = Rc.coral))
                                fr == null -> Unit
                                fr.free -> Text("free", style = RcType.small11_5.copy(color = Rc.mint))
                                fr.suggestion != null -> Text("taken · use ${fr.suggestion}", style = RcType.small11_5.copy(color = Rc.amber),
                                    modifier = Modifier.clickable { portText = fr.suggestion.toString(); portEdited = true })
                                else -> Text("taken", style = RcType.small11_5.copy(color = Rc.amber))
                            }
                        }
                    }
                }
                Box(Modifier.weight(1f)) { Labelled("Project") { ProjectPicker(projects, project) { project = it } } }
            }
            if (template.id == "custom") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1.6f)) { Labelled("Image") { Input(image, { image = it.trim() }, placeholder = "nginx:1.27", mono = true) } }
                    Box(Modifier.weight(1f)) { Labelled("Its port") { Input(containerPort, { containerPort = it.filter(Char::isDigit).take(5) }, placeholder = "80", keyboard = KeyboardType.Number) } }
                }
                Labelled("Environment") {
                    env.forEachIndexed { i, (k, v) ->
                        Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.weight(1f)) { Input(k, { env[i] = it.trim() to v }, placeholder = "NAME", mono = true) }
                            Box(Modifier.weight(1.3f)) { Input(v, { env[i] = k to it }, placeholder = "value", mono = true) }
                            IconBtn(R.drawable.ic_x, "Remove variable", { env.removeAt(i) })
                        }
                    }
                    Text("+ Add variable", style = RcType.body12_5.copy(color = Rc.accentHi), modifier = Modifier.clickable { env.add("" to "") }.padding(vertical = 6.dp, horizontal = 2.dp))
                }
            }
            if (template.password) Labelled("Password") {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).border(1.dp, Rc.hair, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("••••••••••••", style = RcType.body13, modifier = Modifier.weight(1f))
                    Text("Generated", style = RcType.body12_5.copy(color = Rc.soft))
                }
                Hint("Made on the computer. Copy it later with Copy connection string.")
            }
            SwitchRow("Keep data", if (template.id == "custom") "Saved in a volume, so it survives remove and re-create" else "Saved in a volume (${name.ifBlank { "name" }}-data), so it survives remove and re-create", keepData) { keepData = it }
            if (template.id == "custom" && keepData) Labelled("Folder to keep (inside the container)") { Input(dataPath, { dataPath = it.trim() }, placeholder = "/data", mono = true) }
            SwitchRow(
                "Reachable from other devices",
                if (reachable) "On: other devices on your network can connect (0.0.0.0)" else "Off: only this computer can connect (127.0.0.1)", reachable,
            ) { reachable = it }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().clickable { showCmd = !showCmd }.padding(vertical = 6.dp).testTag("show-command"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RcIcon(if (showCmd) R.drawable.ic_down else R.drawable.ic_right, tint = Rc.soft, size = 13.dp)
            Text("Show the command rc will run", style = RcType.body12_5.copy(color = Rc.soft))
        }
        if (showCmd) Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).horizontalScroll(rememberScrollState()).padding(10.dp)) {
            Text(command ?: cmdError ?: "…", style = RcType.mono10.copy(color = if (command == null && cmdError != null) Rc.amber else Rc.text), softWrap = false)
        }
        error?.let { Text(it, style = RcType.body12_5.copy(color = Rc.coral), modifier = Modifier.padding(top = 8.dp)) }
        if (problem != null && (nameEdited || portEdited)) Text(problem, style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Labelled(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(label, style = RcType.body12_5.copy(color = Rc.soft), modifier = Modifier.padding(start = 2.dp, bottom = 5.dp))
        content()
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 4.dp, start = 2.dp))

/** A text box like the mockup's `.in`: sunken, 44 dp, optional hint text on the right. */
@Composable
fun Input(
    value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "", mono: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    /** For the text field itself (test tags, focus); [modifier] styles the box around it. */
    fieldModifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val style = (if (mono) RcType.mono11 else RcType.body13).copy(color = Rc.text)
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).border(1.dp, Rc.hair, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.weight(1f)) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = style.copy(color = Rc.faint))
            BasicTextField(value, onChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(Rc.accent),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false), modifier = fieldModifier.fillMaxWidth())
        }
        trailing?.invoke()
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = RcType.label13)
            Text(subtitle, style = RcType.small11_5)
        }
        RcSwitch(checked, onChange)
    }
}

@Composable
private fun ProjectPicker(projects: List<Project>, path: String?, onPick: (String) -> Unit) {
    val label = projects.firstOrNull { it.path == path }?.name ?: path?.substringAfterLast('/')?.substringAfterLast('\\') ?: "Choose"
    Picker(label, projects.map { it.name }) { name -> projects.firstOrNull { it.name == name }?.let { onPick(it.path) } }
}

@Composable
private fun Picker(label: String, options: List<String>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(Rc.sunken).border(1.dp, Rc.hair, RoundedCornerShape(12.dp))
                .clickable(enabled = options.isNotEmpty()) { open = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = RcType.body13.copy(color = Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            RcIcon(R.drawable.ic_down, tint = Rc.faint, size = 14.dp)
        }
        DropdownMenu(open, { open = false }, containerColor = Rc.raised2) {
            options.forEach { o -> DropdownMenuItem({ Text(o, style = RcType.body13) }, { open = false; onPick(o) }) }
        }
    }
}

/** Plain secondary button, for sheets. */
@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) = RcButton(text, ButtonKind.Ghost, modifier, onClick = onClick)
