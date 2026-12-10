package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.state.WEBHOOK_HELP
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.rememberCopy
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/**
 * A webhook schedule's address ([url]) and [secret] with Copy buttons (feature `webhooks`).
 * [compact] (schedule card): the secret is not printed (Copy still copies it), no explanation, no New secret. Otherwise the editor version:
 * the full secret, how to sign a request, and [onNewSecret] when given.
 */
@Composable
internal fun WebhookInfo(url: String?, secret: String?, compact: Boolean, modifier: Modifier = Modifier, onNewSecret: (() -> Unit)? = null) {
    val copy = rememberCopy()
    Column(modifier.fillMaxWidth().testTag("webhook-info"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (secret == null) {
            Text("Save the schedule to get its address and secret.", style = RcType.small11_5, modifier = Modifier.testTag("webhook-unsaved"))
            return@Column
        }
        Text(url ?: "The address appears when your computer's tunnel is connected.", style = (if (url != null) RcType.mono11 else RcType.small11_5),
            maxLines = if (compact) 1 else 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().testTag("webhook-url").clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 8.dp))
        if (!compact) Text(secret, style = RcType.mono11, modifier = Modifier.fillMaxWidth().testTag("webhook-secret").clip(RoundedCornerShape(10.dp)).background(Rc.sunken).padding(horizontal = 10.dp, vertical = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (url != null) Chip("Copy address", Modifier.testTag("copy-hook-url"), icon = R.drawable.ic_copy) { copy(url) }
            Chip("Copy secret", Modifier.testTag("copy-hook-secret"), icon = R.drawable.ic_copy) { copy(secret) }
            if (!compact && onNewSecret != null) Chip("New secret", Modifier.testTag("rotate-secret"), icon = R.drawable.ic_refresh, onClick = onNewSecret)
        }
        if (!compact) Text(WEBHOOK_HELP, style = RcType.small11_5, modifier = Modifier.testTag("webhook-help"))
    }
}
