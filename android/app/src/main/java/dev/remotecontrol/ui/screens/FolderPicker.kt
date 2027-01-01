package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.remotecontrol.R
import dev.remotecontrol.model.DirEntry
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import java.io.File

/** Browse folders on the laptop. Starts in the home folder. */
@Composable
fun FolderPicker(onPick: (String) -> Unit, onBack: () -> Unit) {
    var path by remember { mutableStateOf("") }
    var dirs by remember { mutableStateOf<List<DirEntry>>(emptyList()) }
    LaunchedEffect(path) { Store.launch("Couldn't open the folder") { dirs = Store.listDirs(path) } }
    val shown = path.ifEmpty { "~" }
    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) {
        TopBar("Choose a project", subtitle = shown, onBack = { if (path.isEmpty() || path == "/") onBack() else path = File(path).parent ?: "" })
        LazyColumn(Modifier.weight(1f)) {
            item {
                if (dirs.isEmpty()) EmptyState("No folders here.")
                else Group {
                    dirs.forEachIndexed { i, d ->
                        GroupItem(d.name, divider = i > 0, leading = { RcIcon(R.drawable.ic_folder) },
                            trailing = { RcIcon(R.drawable.ic_chev, tint = Rc.faint) }, onClick = { path = d.path })
                    }
                }
            }
        }
        if (path.isNotEmpty()) RcButton("Use ${File(path).name}", modifier = Modifier.fillMaxWidth().padding(Rc.gutter)) { onPick(path) }
    }
}
