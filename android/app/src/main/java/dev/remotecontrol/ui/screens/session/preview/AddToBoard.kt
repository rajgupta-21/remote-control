package dev.remotecontrol.ui.screens.session.preview

import dev.remotecontrol.net.reasonOf
import dev.remotecontrol.net.errorText
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R
import dev.remotecontrol.model.BoardSummary
import dev.remotecontrol.state.CAPTURE_MAX_BYTES
import dev.remotecontrol.state.boardSubtitle
import dev.remotecontrol.state.nextCaptureScale
import dev.remotecontrol.state.pngDataUrl
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.Group
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.screens.board.BoardsSource
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The preview as a PNG `data:` URL under [max] bytes: scaled down step by step until it fits (null if even a tenth
 * of the size does not). Runs off the main thread.
 */
fun captureDataUrl(bmp: Bitmap, max: Int = CAPTURE_MAX_BYTES): String? {
    var scale = 1f
    repeat(8) {
        val b = if (scale >= 1f) bmp
        else Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
        val bytes = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        if (b !== bmp) b.recycle()
        if (bytes.size <= max) return pngDataUrl(bytes)
        if (scale <= 0.1f) return null
        scale = nextCaptureScale(scale, bytes.size, max)
    }
    return null
}

/**
 * "Add to board": pick a board of project [cwd] and add [dataUrl] (the captured preview) to it as a new phone frame.
 * Loading, empty and error states; the result stays on screen until the sheet is closed.
 */
@Composable
internal fun AddToBoardSheet(cwd: String, dataUrl: String?, defaultTitle: String, source: BoardsSource, onDismiss: () -> Unit) {
    var boards by remember { mutableStateOf<List<BoardSummary>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf(defaultTitle) }
    var sending by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(attempt) {
        try { boards = source.list(cwd); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = reasonOf(e) }
    }
    val doneAction: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = { RcButton("Done", modifier = Modifier.weight(1f).testTag("add-board-done"), onClick = onDismiss) }
    RcSheet(onDismiss, title = "Add to board", actions = if (done != null) doneAction else null) {
        val list = boards
        when {
            done != null -> Text(done!!, style = RcType.body13, modifier = Modifier.testTag("add-board-ok"))
            dataUrl == null -> ErrorState("Couldn't capture the page", "The preview isn't showing anything yet, or the picture is too large. Wait for the page to load and try again.",
                Modifier.testTag("add-board-capture-failed"), icon = R.drawable.ic_image)
            error != null -> ErrorState("Couldn't load boards", error!!, Modifier.testTag("add-board-error"), icon = R.drawable.ic_image,
                primary = ErrorAction("Try again") { error = null; boards = null; attempt++ })
            list == null -> Row(Modifier.fillMaxWidth().testTag("add-board-loading"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Rc.accentHi, strokeWidth = 2.dp)
                Text("Loading boards…", style = RcType.body13.copy(color = Rc.soft))
            }
            list.isEmpty() -> EmptyState("This project has no boards yet. Create one in Design → Boards, then add the page.", Modifier.testTag("add-board-empty"))
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Frame name", style = RcType.small11_5)
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Rc.sunken).padding(12.dp)) {
                    BasicTextField(title, { title = it.take(200) }, singleLine = true, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent),
                        modifier = Modifier.fillMaxWidth().testTag("add-board-title"))
                }
                Text("Choose a board", style = RcType.small11_5, modifier = Modifier.padding(top = 4.dp))
                Group(Modifier.padding(horizontal = 0.dp)) {
                    list.forEachIndexed { i, b ->
                        GroupItem(
                            b.title.ifBlank { "Untitled board" }, Modifier.testTag("add-board-${b.id}"), divider = i > 0,
                            subtitle = if (sending == b.id) "Adding…" else boardSubtitle(b.frames, b.openComments, b.updatedAt),
                            leading = { RcIcon(R.drawable.ic_image, tint = Rc.faint) },
                            onClick = {
                                if (sending != null) return@GroupItem
                                sending = b.id; problem = null
                                scope.launch {
                                    try {
                                        source.addImageFrame(cwd, b.id, title.trim().ifBlank { defaultTitle }, dataUrl)
                                        done = "Added “${title.trim().ifBlank { defaultTitle }}” to “${b.title.ifBlank { "Untitled board" }}” as a new frame."
                                    } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = errorText("Couldn't add it to the board", e) }
                                    sending = null
                                }
                            },
                        )
                    }
                }
                problem?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral), modifier = Modifier.testTag("add-board-problem")) }
            }
        }
        if (done == null && dataUrl != null && error == null) Text("Your computer must be on to add it. The picture is saved in the board on your computer.",
            style = RcType.small11_5.copy(color = Rc.faint), modifier = Modifier.padding(top = 10.dp))
        if (done == null && (dataUrl == null || error != null)) RcButton("Close", ButtonKind.Ghost, Modifier.fillMaxWidth().padding(top = 8.dp), onClick = onDismiss)
    }
}
