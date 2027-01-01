package dev.remotecontrol.ui.screens.session

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.FileEntry
import dev.remotecontrol.model.OutAttachment
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.AttachmentPreview
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import java.io.ByteArrayOutputStream

private const val MAX_EDGE = 1600
private const val MAX_BYTES = 5 * 1024 * 1024

/** Re-encodes a picked photo to JPEG ≤ 1600 px on the long edge; null if it can't be read or is still too big. */
fun encodeImageForPrompt(bytes: ByteArray, name: String = "photo.jpg"): OutAttachment? {
    val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(src.width, src.height))
    val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
    if (out.size() > MAX_BYTES) return null
    return OutAttachment("image", mime = "image/jpeg", dataB64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), name = name)
}

/** "+" in the composer: attach a photo, or a project file (as an @ reference). */
@Composable
fun AttachSheet(sessionId: String, onDismiss: () -> Unit, onPicked: (AttachmentPreview, OutAttachment) -> Unit) {
    val ctx = LocalContext.current
    var browsing by remember { mutableStateOf(false) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@rememberLauncherForActivityResult
        val name = uri.lastPathSegment?.substringAfterLast('/')?.let { if (it.contains('.')) it else "$it.jpg" } ?: "photo.jpg"
        encodeImageForPrompt(bytes, name)?.let { onPicked(AttachmentPreview(name, image = true), it) } ?: run { Store.errors.value = "That image couldn't be attached" }
    }
    RcSheet(onDismiss = onDismiss, title = if (browsing) "Attach a file" else "Attach") {
        if (!browsing) {
            Group(Modifier.padding(horizontal = 0.dp)) {
                GroupItem("Photo or screenshot", leading = { RcIcon(R.drawable.ic_image) }, onClick = {
                    photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                })
                GroupItem("File from the project", subtitle = "The agent reads it from your computer", divider = true, leading = { RcIcon(R.drawable.ic_at) }, onClick = { browsing = true })
            }
        } else {
            FileBrowser(sessionId) { f -> onPicked(AttachmentPreview(f.path, image = false), OutAttachment("file", path = f.path)) }
        }
    }
}

@Composable
private fun FileBrowser(sessionId: String, onFile: (FileEntry) -> Unit) {
    var path by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(path) { Store.launch("Couldn't load the files") { entries = Store.listFiles(sessionId, path) } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RcIcon(R.drawable.ic_search, tint = Rc.faint, size = 14.dp)
            if (query.isEmpty()) Text("Filter this folder", style = RcType.body13.copy(color = Rc.faint))
            BasicTextField(query, { query = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        Text(if (path.isEmpty()) "Project root" else path, style = RcType.mono10.copy(color = Rc.faint))
        Group(Modifier.padding(horizontal = 0.dp)) {
            if (path.isNotEmpty()) GroupItem("..", leading = { RcIcon(R.drawable.ic_back) }, onClick = { path = path.substringBeforeLast('/', "") })
            entries.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }.forEachIndexed { i, e ->
                GroupItem(e.name, mono = !e.dir, divider = i > 0 || path.isNotEmpty(), leading = { RcIcon(if (e.dir) R.drawable.ic_folder else R.drawable.ic_file) },
                    onClick = { if (e.dir) { path = e.path; query = "" } else onFile(e) })
            }
        }
    }
}
