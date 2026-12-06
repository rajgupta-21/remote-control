package dev.remotecontrol.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** One action on an error page. */
data class ErrorAction(val label: String, val onClick: () -> Unit)

/**
 * A full error page: a calm icon, one-line title, the cause in plain words, one main action (plus an optional second),
 * and "Details" that expands to the technical message with a copy button. Used wherever an error blocks a screen;
 * toasts are only for short confirmations.
 */
@Composable
fun ErrorState(
    title: String,
    cause: String,
    modifier: Modifier = Modifier,
    icon: Int = R.drawable.ic_cloud,
    primary: ErrorAction? = null,
    secondary: ErrorAction? = null,
    details: String? = null,
    command: String? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 36.dp).testTag("error-state"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(Rc.raised), contentAlignment = Alignment.Center) { RcIcon(icon, tint = Rc.soft, size = 22.dp) }
        Text(title, style = RcType.sheet16)
        Text(cause, style = RcType.body13.copy(color = Rc.soft, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        command?.let { c ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).clickable { clip.setText(AnnotatedString(c)) }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(c, style = RcType.mono11, modifier = Modifier.weight(1f))
                RcIcon(R.drawable.ic_copy, tint = Rc.faint, size = 14.dp)
            }
        }
        if (primary != null || secondary != null) Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            secondary?.let { RcButton(it.label, ButtonKind.Ghost, Modifier.weight(1f), onClick = it.onClick) }
            primary?.let { RcButton(it.label, modifier = Modifier.weight(1f), onClick = it.onClick) }
        }
        details?.let { d ->
            Text(if (open) "Hide details" else "Details", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.clickable { open = !open }.padding(6.dp))
            AnimatedVisibility(open) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(10.dp), verticalAlignment = Alignment.Top) {
                    Text(d, style = RcType.mono10.copy(color = Rc.soft), modifier = Modifier.weight(1f))
                    IconBtn(R.drawable.ic_copy, "Copy details", { clip.setText(AnnotatedString(d)) }, tint = Rc.faint)
                }
            }
        }
    }
}

/** Slim line above every main screen when the phone isn't connected: tap to connect or retry. */
@Composable
fun ConnBanner(text: String, action: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(Rc.raised).clickable(onClick = onClick).padding(horizontal = Rc.gutter, vertical = 9.dp).testTag("conn-banner"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(Rc.amber))
        Text(text, style = RcType.small11_5.copy(color = Rc.soft), modifier = Modifier.weight(1f), maxLines = 1)
        Text(action, style = RcType.small11_5.copy(color = Rc.accentHi))
    }
}
