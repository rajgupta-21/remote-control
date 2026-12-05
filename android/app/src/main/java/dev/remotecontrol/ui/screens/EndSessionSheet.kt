package dev.remotecontrol.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import dev.remotecontrol.model.WorktreeInfo
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.RcType

/** Ending a session that runs in its own worktree: keep it, merge its branch into the base, or delete both. */
/** Worktrees the computer remembers. Tests pass a fake. */
interface WorktreeSource {
    suspend fun list(): List<dev.remotecontrol.model.KeptWorktree>
    suspend fun finish(path: String, action: String)
}

object StoreWorktrees : WorktreeSource {
    override suspend fun list() = dev.remotecontrol.state.Store.listWorktrees()
    override suspend fun finish(path: String, action: String) = dev.remotecontrol.state.Store.finishWorktree(path, action)
}

@Composable
fun EndSessionSheet(worktree: WorktreeInfo, onPick: (String) -> Unit, onDismiss: () -> Unit, title: String = "End session") {
    RcSheet(onDismiss, title = title) {
        Text("${worktree.branch} · from ${worktree.base}", style = RcType.small11_5)
        Group {
            GroupItem("Keep worktree", subtitle = "Leave the folder and branch for later", onClick = { onPick("keep") })
            GroupItem("Merge into ${worktree.base}", subtitle = "Needs committed work and a clean ${worktree.base}", divider = true, onClick = { onPick("merge") })
            GroupItem("Delete worktree", subtitle = "Remove the folder and the branch", divider = true, onClick = { onPick("delete") })
        }
    }
}
