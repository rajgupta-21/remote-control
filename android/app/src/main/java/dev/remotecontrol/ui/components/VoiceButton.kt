package dev.remotecontrol.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import dev.remotecontrol.voice.VoiceEngine
import dev.remotecontrol.voice.VoiceListener

/** Voice state shared by the mic button and the listening strip above the composer. */
class VoiceSession {
    var listening by mutableStateOf(false)
    var text by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var sendWhenDone by mutableStateOf(false)
    /** A spoken message was inserted and should be sent once the composer has seen the new text. */
    var sendPending by mutableStateOf(false)
}

/** Tap = listen, then ✓ inserts; long-press = speak and send on release. */
@Composable
fun VoiceMic(engine: VoiceEngine, v: VoiceSession, current: () -> String, onValueChange: (String) -> Unit, onSend: () -> Unit) {
    /** Inserts [t] after the draft; returns the resulting text. */
    fun insert(t: String): String {
        if (t.isBlank()) return current()
        return listOf(current().trimEnd(), t.trim()).filter { it.isNotEmpty() }.joinToString(" ").also(onValueChange)
    }
    val listener = remember(engine) {
        object : VoiceListener {
            override fun partial(text: String) { v.text = text }
            override fun final(text: String) {
                if (text.isNotBlank()) v.text = text
                if (v.sendWhenDone) { val after = insert(v.text); v.listening = false; v.text = ""; v.sendWhenDone = false; v.sendPending = after.isNotBlank() }
            }
            override fun error(message: String) { v.error = message; v.listening = false; v.sendWhenDone = false }
        }
    }
    var pendingSend by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { v.listening = true; v.sendWhenDone = pendingSend; engine.start(listener) } else v.error = "Microphone permission is off"
    }
    fun begin(send: Boolean) {
        v.text = ""; v.error = null
        if (engine.needsPermission()) { pendingSend = send; ask.launch(Manifest.permission.RECORD_AUDIO); return }
        v.listening = true; v.sendWhenDone = send
        engine.start(listener)
    }
    Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(if (v.listening) Rc.accentWash else Rc.raised)
            .semantics { contentDescription = "Voice input" }
            .pointerInput(engine) {
                detectTapGestures(
                    onTap = { if (v.listening) engine.stop() else begin(send = false) },
                    onLongPress = { begin(send = true) },
                    onPress = { if (tryAwaitRelease() && v.sendWhenDone && v.listening) engine.stop() },
                )
            },
        contentAlignment = Alignment.Center,
    ) { RcIcon(R.drawable.ic_mic, tint = if (v.listening) Rc.accent else Rc.soft) }
}

/** "Listening…" with live text, ✓ insert and ✕ cancel; or the last voice error. */
@Composable
fun VoiceStrip(engine: VoiceEngine, v: VoiceSession, current: () -> String, onValueChange: (String) -> Unit) {
    v.error?.let { e ->
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(e, style = RcType.small11_5.copy(color = Rc.amber), modifier = Modifier.weight(1f))
            IconBtn(R.drawable.ic_x, "Dismiss", { v.error = null }, tint = Rc.faint)
        }
    }
    if (!v.listening || v.sendWhenDone && v.text.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(12.dp)).background(Rc.raised2).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(if (v.sendWhenDone) "Release to send" else "Listening…", style = RcType.small11_5.copy(color = Rc.accent))
            if (v.text.isNotEmpty()) Text(v.text, style = RcType.body13)
        }
        if (!v.sendWhenDone) {
            IconBtn(R.drawable.ic_x, "Cancel voice", { engine.cancel(); v.listening = false; v.text = "" }, tint = Rc.faint)
            IconBtn(R.drawable.ic_check, "Insert", {
                val t = v.text
                engine.cancel(); v.listening = false; v.text = ""
                if (t.isNotBlank()) onValueChange(listOf(current().trimEnd(), t.trim()).filter { it.isNotEmpty() }.joinToString(" "))
            }, tint = Rc.accent)
        }
    }
}
