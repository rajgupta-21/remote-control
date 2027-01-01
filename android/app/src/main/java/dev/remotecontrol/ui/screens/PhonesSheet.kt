package dev.remotecontrol.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import dev.remotecontrol.R
import dev.remotecontrol.model.PairedPhone
import dev.remotecontrol.net.reasonOf
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.SkeletonRows
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch

/** "This phone", "Connected now", "last used 2 d ago". */
fun phoneLine(p: PairedPhone, now: Long): String = when {
    p.you -> "This phone"
    p.online -> "Connected now"
    else -> dev.remotecontrol.data.Computers.lastUsed(p.lastSeenAt, now).replaceFirstChar { it.uppercase() }
}

/** The phones that may use this computer. A lost one is removed here and can't come back without a new code. */
@Composable
fun PhonesSheet(onDismiss: () -> Unit, load: suspend () -> List<PairedPhone> = { Store.phoneList() }, remove: suspend (String) -> Unit = { Store.phoneRemove(it) }) {
    var tries by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<PairedPhone?>(null) }
    val scope = rememberCoroutineScope()
    val list by produceState<Result<List<PairedPhone>>?>(null, tries) { value = try { Result.success(load()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) } }
    RcSheet(onDismiss = onDismiss, title = "Phones") {
        val l = list
        when {
            l == null -> SkeletonRows()
            l.isFailure -> ErrorState("The phones could not be loaded", reasonOf(l.exceptionOrNull()!!), icon = R.drawable.ic_phone, primary = ErrorAction("Retry") { tries++ })
            l.getOrThrow().isEmpty() -> EmptyState("No phone has its own key yet. Run rc pair on the computer and scan the new code, then only phones on this list can connect.", icon = R.drawable.ic_phone)
            else -> l.getOrThrow().sortedByDescending { it.you }.forEachIndexed { i, p ->
                GroupItem(p.name, subtitle = phoneLine(p, System.currentTimeMillis()), divider = i > 0, leading = { RcIcon(R.drawable.ic_phone) },
                    trailing = { if (!p.you) TextButton({ removing = p }) { Text("Remove", style = RcType.label13.copy(color = Rc.coral)) } })
            }
        }
    }
    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null }, containerColor = Rc.raised,
            title = { Text("Remove ${p.name}?", style = RcType.sheet16) },
            text = { Text("It is disconnected now and can't use this computer again until it scans a new code.", style = RcType.body12_5.copy(color = Rc.soft)) },
            confirmButton = { TextButton({ removing = null; scope.launch { try { remove(p.phoneId); tries++ } catch (e: Exception) { Store.fail("Couldn't remove the phone", e) } } }) { Text("Remove", style = RcType.label13.copy(color = Rc.coral)) } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel", style = RcType.label13) } },
        )
    }
}
