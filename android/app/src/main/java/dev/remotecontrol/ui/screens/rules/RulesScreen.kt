package dev.remotecontrol.ui.screens.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.rules.RulesSource
import dev.remotecontrol.rules.StoreRules
import dev.remotecontrol.ui.components.BottomNav
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.Tab
import dev.remotecontrol.ui.screens.LibrarySection
import dev.remotecontrol.ui.screens.LibrarySections
import dev.remotecontrol.ui.screens.librarySections
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.File

/** Projects to pick rules for: the last one used first, then every folder a session ran in. */
fun rulesProjects(state: AppState, lastProject: String?): List<String> =
    (listOfNotNull(lastProject) + state.sessions.values.map { it.summary.cwd }).filter { it.isNotBlank() }.distinct()

/** Library → Rules: the Library title and switch, a project picker, then [RulesPane]. */
@Composable
fun RulesScreen(
    state: AppState, lastProject: String?, onNavigate: (Tab) -> Unit, onSection: (LibrarySection) -> Unit,
    onOpenRules: (scope: String, project: String) -> Unit, onOpenMemory: (project: String, file: String) -> Unit,
    source: RulesSource = StoreRules,
) {
    val projects = rulesProjects(state, lastProject)
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val project = picked?.takeIf { it in projects } ?: projects.firstOrNull()
    RcScreen(header = {
        Column(Modifier.padding(horizontal = Rc.gutter).padding(top = Rc.space.s, bottom = Rc.space.s), verticalArrangement = Arrangement.spacedBy(Rc.space.s)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Library", style = RcType.title22, modifier = Modifier.weight(1f))
                if (project != null) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        Chip(File(project).name, Modifier.testTag("rules-project-picker"), icon = R.drawable.ic_folder, dropdown = projects.size > 1) { if (projects.size > 1) menu = true }
                        DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                            projects.forEach { p -> DropdownMenuItem({ Text(File(p).name, style = RcType.body13) }, { menu = false; picked = p }) }
                        }
                    }
                }
            }
            LibrarySections(LibrarySection.Rules, librarySections(state.machine).let { if (LibrarySection.Rules in it) it else it + LibrarySection.Rules }, onSection)
        }
    }, bottom = { BottomNav(Tab.Library, onNavigate) }) {
        if (project == null) EmptyState("Start a session in a project first. Rules belong to a project, or to all of them.")
        else androidx.compose.runtime.key(project) { RulesPane(project, source, onOpenRules = { onOpenRules(it, project) }, onOpenMemory = { onOpenMemory(project, it) }) }
    }
}
