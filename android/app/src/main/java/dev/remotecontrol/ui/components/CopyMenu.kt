package dev.remotecontrol.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** One thing a copy menu offers: the menu label ("Copy path") and the exact text that goes on the clipboard. */
data class CopyChoice(val label: String, val text: String)

/**
 * Returns a function that puts text on the clipboard and shows the short "Copied" banner
 * (the app-wide banner in AppNav, the same one other short confirmations use).
 */
@Composable
fun rememberCopy(): (String) -> Unit {
    val clip = LocalClipboardManager.current
    return remember(clip) { { text -> clip.setText(AnnotatedString(text)); Store.errors.value = "Copied" } }
}

/**
 * The shared long-press copy menu. [full] (optional) is shown unshortened at the top, so a title that is
 * ellipsized in its row can be read (and selected) in full; each [choices] item copies its exact text.
 */
@Composable
fun CopyMenu(expanded: Boolean, onDismiss: () -> Unit, choices: List<CopyChoice>, full: String? = null) {
    val copy = rememberCopy()
    DropdownMenu(expanded, onDismiss, containerColor = Rc.raised2) {
        if (full != null) {
            SelectionContainer {
                Text(full, style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.testTag("copy-menu-full").widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp))
            }
            HorizontalDivider(color = Rc.hair)
        }
        choices.forEach { c ->
            DropdownMenuItem({ Text(c.label, style = RcType.body13) }, { onDismiss(); copy(c.text) })
        }
    }
}
