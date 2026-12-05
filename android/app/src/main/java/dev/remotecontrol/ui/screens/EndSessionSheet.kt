package dev.remotecontrol.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.remotecontrol.model.WorktreeInfo
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.RcType

/** Ending a session that runs in its own worktree: keep it, merge its branch into the base, or delete both. */
@Composable
fun EndSessionSheet(worktree: WorktreeInfo, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    RcSheet(onDismiss, title = "End session") {
        Text("${worktree.branch} · from ${worktree.base}", style = RcType.small11_5)
        Group {
            GroupItem("Keep worktree", subtitle = "Leave the folder and branch for later", onClick = { onPick("keep") })
            GroupItem("Merge into ${worktree.base}", subtitle = "Needs committed work and a clean ${worktree.base}", divider = true, onClick = { onPick("merge") })
            GroupItem("Delete worktree", subtitle = "Remove the folder and the branch", divider = true, onClick = { onPick("delete") })
        }
    }
}
