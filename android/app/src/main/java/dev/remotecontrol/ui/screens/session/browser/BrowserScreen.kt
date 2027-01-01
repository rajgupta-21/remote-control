package dev.remotecontrol.ui.screens.session.browser

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.remotecontrol.R
import dev.remotecontrol.model.BrowserField
import dev.remotecontrol.model.BrowserStep
import dev.remotecontrol.model.Event
import dev.remotecontrol.net.reasonOf
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.Chip
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.IconBtn
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.RowAction
import dev.remotecontrol.ui.components.SkeletonRows
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.components.landscapeMode
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What is on the screen now. */
private class Shown(val image: ImageBitmap, val w: Float, val h: Float, val mark: Mark?, val at: Long)

/** The line under the title: who is doing what, or why nothing moves. */
fun browserLine(v: Event.Browser, agent: String, online: Boolean, lastPicture: String?): String = when {
    !online -> if (lastPicture == null) "Reconnecting…" else "Reconnecting… This picture is from $lastPicture"
    v.control == "you" -> v.ask?.let { "You have control: $it" } ?: "You have control. $agent waits."
    v.ask != null -> "$agent asks you: ${v.ask}"
    else -> v.step?.text ?: "Starting…"
}

private val CLOCK = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss", java.util.Locale.US)
private fun clock(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(CLOCK)

/**
 * The agent's browser, live. Pictures come only while this page is open and the app is in front; leaving it, locking the
 * phone or switching apps ends them, and the agent works on. [dock]: an approval that waits is answered here too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(
    id: String, view: Event.Browser?, closed: Event.Browser?, agent: String, online: Boolean, onBack: () -> Unit,
    takeOver: Boolean = false, dock: (@Composable () -> Unit)? = null, source: BrowserSource = StoreBrowser,
) {
    var turned by rememberSaveable { mutableStateOf(false) }
    val wide = landscapeMode(turned)
    BackHandler { if (turned) turned = false else onBack() }
    if (view == null) {
        LaunchedEffect(Unit) { turned = false }
        RcScreen(header = { TopBar("Browser", onBack = onBack) }) {
            EmptyState(listOfNotNull(closed?.why, "The browser is closed.".takeIf { closed?.why == null }, "Ask $agent to open a page, and it starts again. Your logins are kept.").joinToString(" "),
                action = "Back to chat", onAction = onBack, icon = R.drawable.ic_globe)
        }
        return
    }
    val scope = rememberCoroutineScope()
    val you = view.control == "you"
    var shown by remember { mutableStateOf<Shown?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    var ratio by remember { mutableStateOf<Float?>(null) }
    var locked by rememberSaveable { mutableStateOf(false) }
    var field by remember { mutableStateOf(BrowserField()) }
    var steps by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val act: (String, suspend () -> Unit) -> Unit = { what, run -> scope.launch { try { run() } catch (e: Exception) { Store.fail(what, e) } } }
    val control: (Boolean) -> Unit = { take -> field = BrowserField(); act(if (take) "Couldn't take over" else "Couldn't hand back") { source.control(id, take) } }
    LaunchedEffect(Unit) { if (takeOver && !you) control(true) }

    // ---- the pictures ----
    val life = LocalLifecycleOwner.current
    LaunchedEffect(id, online, ratio != null, tries) {
        val first = ratio ?: return@LaunchedEffect
        if (!online) return@LaunchedEffect
        life.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                coroutineScope {
                    // listening before the first one can come: it isn't repeated
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        source.pictures(id).collect { f ->
                            decode(f.jpeg)?.let { shown = Shown(it, f.w, f.h, f.mark, System.currentTimeMillis()) }
                            runCatching { source.got() }
                        }
                    }
                    source.watch(id, ratio ?: first)
                    failed = null
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { failed = reasonOf(e) } finally { source.unwatch(id) }
        }
    }
    val typing = WindowInsets.isImeVisible
    LaunchedEffect(ratio) { val r = ratio ?: return@LaunchedEffect; delay(250); if (shown != null) runCatching { source.fit(r) } }

    val turn: @Composable () -> Unit = { IconBtn(R.drawable.ic_rotate, if (turned) "Turn back" else "Landscape", { turned = !turned }, Modifier.testTag("landscape"), tint = if (turned) Rc.accentHi else Rc.soft) }
    val lock: @Composable () -> Unit = {
        IconBtn(if (locked) R.drawable.ic_lock else R.drawable.ic_unlock, if (locked) "Unlock the page" else "Lock the page", { locked = !locked }, Modifier.testTag("lock"), tint = if (locked) Rc.accentHi else Rc.soft)
    }
    val more: @Composable () -> Unit = {
        Box {
            IconBtn(R.drawable.ic_more, "More", { menu = true })
            DropdownMenu(menu, { menu = false }, containerColor = Rc.raised2) {
                DropdownMenuItem({ Text("Steps", style = RcType.body13) }, { menu = false; steps = true })
                if (you) DropdownMenuItem({ Text("Reload page", style = RcType.body13) }, { menu = false; act("Couldn't reload the page") { source.press(id, "reload") } })
                DropdownMenuItem({ Text("Close browser", style = RcType.body13) }, { menu = false; act("Couldn't close the browser") { source.close(id) } })
                DropdownMenuItem({ Text("Clear browser data", style = RcType.body13.copy(color = Rc.coral)) }, { menu = false; clearing = true })
            }
        }
    }
    val line: @Composable () -> Unit = {
        Text(browserLine(view, agent, online, shown?.let { clock(it.at) }), style = RcType.small11_5.copy(color = if (view.ask != null && !you && online) Rc.amber else Rc.soft),
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("browser-line"))
    }
    val picture: @Composable (Modifier) -> Unit = { m ->
        Box(m.background(Rc.sunken).onSizeChanged { if (!typing && it.height > 0) ratio = it.width.toFloat() / it.height }, contentAlignment = Alignment.Center) {
            val s = shown
            when {
                // offline, the last picture stays; a live view that was refused says so
                s != null && (failed == null || !online) -> LivePicture(s.image, s.w, s.h, s.mark, hands = you && online && !locked,
                    onTap = { p -> act("Couldn't tap the page") { field = source.tap(id, p.x, p.y) } },
                    onScroll = { p, pages -> act("Couldn't scroll the page") { source.scroll(id, p.x, p.y, pages.coerceIn(-5f, 5f)) } },
                    modifier = Modifier.fillMaxSize().testTag("live-picture"))
                failed != null && online -> ErrorState("The live view could not be loaded", failed!!, icon = R.drawable.ic_globe, primary = ErrorAction("Retry") { failed = null; tries++ })
                else -> Text(if (online) "Loading the page…" else "Reconnecting…", style = RcType.body13.copy(color = Rc.soft))
            }
        }
    }
    val hands: @Composable () -> Unit = {
        if (field.kind != "none") TypeBar(field,
            onType = { t -> act("Couldn't type") { source.type(id, t) } },
            onEnter = { act("Couldn't press Enter") { field = source.key(id, "Enter") } },
            onClear = { act("Couldn't clear the field") { source.press(id, "clear") } })
    }

    if (wide) RcScreen {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            // In landscape the height is scarce, so the buttons stand beside the page.
            Column(Modifier.fillMaxHeight().width(72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                turn()
                if (you) { lock(); IconBtn(R.drawable.ic_left, "Previous page", { act("Couldn't go back") { source.press(id, "back") } }) }
                more()
                Spacer(Modifier.weight(1f))
                val color = if (you || view.ask != null) Rc.accentHi else Rc.soft
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = online) { control(!you) }.padding(vertical = 10.dp).testTag("control"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    dev.remotecontrol.ui.components.RcIcon(if (you) R.drawable.ic_check else R.drawable.ic_cursor, tint = color)
                    Text(if (you) "Hand back" else "Take over", style = RcType.tiny11.copy(color = color, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // the page gets the room; the line comes only when there is something to do or to wait for
                if (!online || (view.ask != null && !you)) Box(Modifier.padding(horizontal = Rc.space.s, vertical = 4.dp)) { line() }
                picture(Modifier.weight(1f).fillMaxWidth())
                if (you) hands()
            }
            dock?.let { Box(Modifier.width(340.dp).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) { it() } }
        }
    } else RcScreen(
        maxBottomFraction = 0.8f,
        header = {
            TopBar(view.site.ifEmpty { "Browser" }, subtitle = view.title.ifEmpty { null }, onBack = onBack) { turn(); more() }
            Row(Modifier.fillMaxWidth().padding(start = Rc.gutter, end = Rc.gutter, bottom = Rc.space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.m)) {
                Box(Modifier.weight(1f)) { line() }
                Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { steps = true }.padding(horizontal = 4.dp, vertical = 4.dp)) { RowAction("Steps") }
            }
        },
        bottom = {
            Column(Modifier.fillMaxWidth()) {
                dock?.invoke()
                if (you) hands()
                if (dock == null) Row(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter, vertical = Rc.space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.s)) {
                    if (you) {
                        IconBtn(R.drawable.ic_left, "Previous page", { act("Couldn't go back") { source.press(id, "back") } })
                        lock()
                        RcButton("Hand back", ButtonKind.Primary, Modifier.weight(1f).testTag("control"), enabled = online) { control(false) }
                    } else RcButton("Take over", if (view.ask != null) ButtonKind.Primary else ButtonKind.Ghost, Modifier.weight(1f).testTag("control"), enabled = online) { control(true) }
                }
            }
        },
    ) { picture(Modifier.weight(1f).fillMaxWidth()) }

    view.dialog?.takeIf { you }?.let { d ->
        AlertDialog(
            onDismissRequest = {}, containerColor = Rc.raised,
            title = { Text("The page says", style = RcType.sheet16) }, text = { Text(d.text, style = RcType.body12_5.copy(color = Rc.soft)) },
            confirmButton = { TextButton({ act("Couldn't answer the page") { source.answer(id, true) } }) { Text(if (d.choice) "Agree" else "Close", style = RcType.label13.copy(color = Rc.accentHi)) } },
            dismissButton = if (d.choice) ({ TextButton({ act("Couldn't answer the page") { source.answer(id, false) } }) { Text("Cancel", style = RcType.label13) } }) else null,
        )
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false }, containerColor = Rc.raised,
        title = { Text("Clear browser data?", style = RcType.sheet16) },
        text = { Text("The browser closes, and every login and cookie in it is removed. Your own browsers are not touched.", style = RcType.body12_5.copy(color = Rc.soft)) },
        confirmButton = { TextButton({ clearing = false; act("Couldn't clear the browser data") { source.clear() } }) { Text("Clear", style = RcType.label13.copy(color = Rc.coral)) } },
        dismissButton = { TextButton({ clearing = false }) { Text("Cancel", style = RcType.label13) } },
    )
    if (steps) StepsSheet(id, source) { steps = false }
}

/** Text goes here first and then into the page's field: the picture is too slow to type on directly. */
@Composable
private fun TypeBar(field: BrowserField, onType: (String) -> Unit, onEnter: () -> Unit, onClear: () -> Unit) {
    var text by remember(field) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val secret = field.kind == "secret"
    val send = { if (text.isNotEmpty()) { onType(text); text = "" } }
    LaunchedEffect(field) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter).padding(top = Rc.space.s), verticalArrangement = Arrangement.spacedBy(Rc.space.s)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.raised).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                if (text.isEmpty()) Text(field.label.ifEmpty { if (secret) "Password or code" else "Type here" }, style = RcType.body13.copy(color = Rc.faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
                BasicTextField(text, { text = it }, textStyle = RcType.body13, cursorBrush = SolidColor(Rc.accent), singleLine = true,
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }), modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("type-here"))
            }
            IconBtn(R.drawable.ic_send, "Put in the page", send, tint = if (text.isEmpty()) Rc.faint else Rc.accentHi)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Rc.space.s), verticalAlignment = Alignment.CenterVertically) {
            Chip("Press Enter", onClick = onEnter)
            Chip("Clear field", onClick = onClear)
            if (secret) Text("The agent never sees this.", style = RcType.tiny11.copy(color = Rc.soft), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StepsSheet(id: String, source: BrowserSource, onDismiss: () -> Unit) {
    var tries by remember { mutableIntStateOf(0) }
    val list by produceState<Result<List<BrowserStep>>?>(null, tries) { value = null; value = try { Result.success(source.steps(id).asReversed()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) } }
    RcSheet(onDismiss = onDismiss, title = "Steps") {
        val l = list
        when {
            l == null -> SkeletonRows()
            l.isFailure -> ErrorState("The steps could not be loaded", reasonOf(l.exceptionOrNull()!!), icon = R.drawable.ic_list, primary = ErrorAction("Retry") { tries++ })
            l.getOrThrow().isEmpty() -> EmptyState("No steps yet. They appear here as soon as the browser does something.", icon = R.drawable.ic_list)
            else -> Column(verticalArrangement = Arrangement.spacedBy(Rc.space.m)) { l.getOrThrow().forEach { s -> StepRow(id, s, source) } }
        }
    }
}

@Composable
private fun StepRow(id: String, s: BrowserStep, source: BrowserSource) {
    val pic by produceState<ImageBitmap?>(null, s.n) { if (s.pic) value = try { source.stepPicture(id, s.n) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.m)) {
        Box(Modifier.size(48.dp, 64.dp).clip(RoundedCornerShape(6.dp)).background(Rc.raised2)) {
            if (pic == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { dev.remotecontrol.ui.components.RcIcon(R.drawable.ic_globe, tint = Rc.faint) }
            pic?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
        }
        Column(Modifier.weight(1f)) {
            Text(s.text, style = RcType.body13, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(clock(s.at), style = RcType.small11_5)
        }
    }
}

/** The browser in the chat: what it is doing, and the button that starts the live view. No picture, so nothing is streamed from here. */
@Composable
fun BrowserCard(v: Event.Browser, agent: String, onWatch: () -> Unit, onTakeOver: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Rc.raised).heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 10.dp).testTag("browser-card"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rc.space.m)) {
        dev.remotecontrol.ui.components.RcIcon(R.drawable.ic_globe, tint = if (v.open) Rc.accentHi else Rc.faint)
        Column(Modifier.weight(1f)) {
            Text(v.site.ifEmpty { "Browser" }, style = RcType.head14, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (v.open) browserLine(v, agent, true, null) else v.why ?: "Browser closed", maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = RcType.small11_5.copy(color = if (v.open && v.ask != null && v.control != "you") Rc.amber else Rc.soft))
        }
        if (v.open) {
            if (v.ask != null && v.control != "you") RcButton("Take over", onClick = onTakeOver) else RcButton("Watch live", ButtonKind.Ghost, onClick = onWatch)
        }
    }
}
