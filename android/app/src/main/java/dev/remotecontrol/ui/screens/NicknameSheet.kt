package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType

/** Name a computer on this phone only ("Work laptop" instead of its host name). Empty = use the computer's own name. */
@Composable
fun NicknameSheet(computerName: String, current: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var text by remember { mutableStateOf(current.orEmpty()) }
    RcSheet(onDismiss, title = "Rename computer", actions = {
        RcButton("Save", modifier = Modifier.weight(1f).testTag("nickname-save")) { onSave(text.trim().ifEmpty { null }); onDismiss() }
    }) {
        Text("Nickname", style = RcType.small11_5, modifier = Modifier.padding(bottom = Rc.space.s))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(Rc.space.m)) {
            if (text.isEmpty()) Text(computerName, style = RcType.body13.copy(color = Rc.faint))
            BasicTextField(text, { text = it }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().testTag("nickname-field"))
        }
        Text("Only on this phone. Leave it empty to use “$computerName”.", style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = Rc.space.s))
    }
}
