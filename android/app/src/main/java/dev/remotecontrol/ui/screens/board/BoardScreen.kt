package dev.remotecontrol.ui.screens.board

import dev.remotecontrol.net.reasonOf
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import dev.remotecontrol.R
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.BoardBridge
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.ErrorAction
import dev.remotecontrol.ui.components.ErrorState
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.RcSheet
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

/** The board page's origin. Nothing is loaded from it: the page comes from the daemon as data. */
internal const val BOARD_BASE_URL = "https://board.rc.local/"
/** The only origin allowed to use the bridge. */
internal const val BOARD_ORIGIN = "https://board.rc.local"

/**
 * One board, full screen: the board page (from the daemon's `boardPage`) in a WebView. The page's requests go over
 * the app's own authenticated connection with the project folder and board added ([BoardBridge]); board events are
 * forwarded to it. Back leaves the board.
 */
@Composable
fun BoardScreen(cwd: String, boardId: String, title: String, onBack: () -> Unit, source: BoardsSource = StoreBoards) {
    var html by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var file by remember { mutableStateOf<File?>(null) }
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    LaunchedEffect(attempt) {
        if (!webMessagesSupported()) { error = "This board needs a newer Android System WebView. Update it from Google Play, then try again."; return@LaunchedEffect }
        try { html = source.page(); error = null } catch (e: CancellationException) { throw e } catch (e: Exception) { error = reasonOf(e) }
    }

    RcScreen(header = { TopBar(title.ifBlank { "Board" }, subtitle = java.io.File(cwd).name, onBack = onBack) }) {
        val h = html
        when {
            error != null -> ErrorState("Couldn't open the board", error!!, Modifier.testTag("board-error"), icon = R.drawable.ic_image,
                primary = ErrorAction("Try again") { error = null; attempt++ }, secondary = ErrorAction("Back", onBack))
            h == null -> Column(Modifier.fillMaxSize().testTag("board-loading"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Rc.accent, strokeWidth = 2.dp)
                Spacer(Modifier.height(12.dp))
                Text("Opening the board…", style = RcType.body13.copy(color = Rc.soft))
            }
            else -> Box(Modifier.fillMaxSize()) { BoardWeb(h, cwd, boardId, source, onFile = { file = it }) }
        }
    }

    file?.let { f ->
        RcSheet(onDismiss = { file = null }, title = f.name, actions = {
            RcButton("Share file", ButtonKind.Ghost, Modifier.weight(1f)) { file = null; shareHtml(ctx, f) }
            RcButton("Print or save PDF", modifier = Modifier.weight(1f)) { file = null; printHtml(ctx, f) }
        }) {
            Text("Print it (or choose “Save as PDF” as the printer), or share the HTML file.", style = RcType.body13.copy(color = Rc.soft))
        }
    }
}

/** True when the WebView can limit the bridge to the board page's own origin and main frame. */
internal fun webMessagesSupported(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) }.getOrDefault(false)

@SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
@Composable
private fun BoardWeb(html: String, cwd: String, boardId: String, source: BoardsSource, onFile: (File) -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    val onFileNow by rememberUpdatedState(onFile)
    /** The page's file input (sketch to wireframe) waits on this. */
    var pendingFiles by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        pendingFiles?.onReceiveValue(uri?.let { arrayOf(it) }); pendingFiles = null
    }

    /** The page's channel back, set when its main frame says "ready". */
    var proxy by remember { mutableStateOf<JavaScriptReplyProxy?>(null) }
    fun toPage(msg: String) { val w = web ?: return; w.post { runCatching { proxy?.postMessage(msg) } } }
    fun reply(json: String) = toPage(BoardBridge.toPage(reply = json))
    fun handle(json: String) {
        when (val p = BoardBridge.parse(json, cwd, boardId)) {
            null -> Unit
            is BoardBridge.Parsed.Reject -> reply(p.reply)
            is BoardBridge.Parsed.Send -> scope.launch {
                val r = try { BoardBridge.okReply(p.id, source.raw(p.type, p.body, p.timeoutMs)) }
                catch (e: CancellationException) { throw e }
                catch (e: RcException) { BoardBridge.errorReply(p.id, BoardBridge.errorCode(e.code), reasonOf(e)) }
                catch (e: Exception) { BoardBridge.errorReply(p.id, "internal", reasonOf(e)) }
                reply(r)
            }
        }
    }

    LaunchedEffect(source) {
        source.events.collect { e -> if (BoardBridge.forwards(e)) toPage(BoardBridge.toPage(event = e.toString())) }
    }
    DisposableEffect(Unit) {
        onDispose {
            pendingFiles?.onReceiveValue(null); pendingFiles = null
            web?.let { w -> runCatching { WebViewCompat.removeWebMessageListener(w, "RcBridge") }; w.stopLoading(); w.destroy() }
            proxy = null
            web = null
        }
    }

    AndroidView(modifier = Modifier.fillMaxSize().testTag("board-web"), factory = { c ->
        WebView(c).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.setSupportMultipleWindows(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            // Only the board page's own origin and main frame get `RcBridge`: sandboxed design frames (origin "null")
            // and the live-app frame (another origin) cannot reach the app's connection.
            WebViewCompat.addWebMessageListener(this, "RcBridge", setOf(BOARD_ORIGIN)) { _, message, _, isMainFrame, replyProxy ->
                when (val m = BoardBridge.message(message.data ?: "", isMainFrame)) {
                    null -> Unit
                    BoardBridge.Msg.Ready -> proxy = replyProxy
                    is BoardBridge.Msg.Request -> { proxy = replyProxy; scope.launch { handle(m.json) } }
                    is BoardBridge.Msg.Copy -> clip.setText(AnnotatedString(m.text))
                    is BoardBridge.Msg.OpenHtml -> scope.launch {
                        runCatching { writeExport(ctx, BoardBridge.htmlFileName(m.name), m.html) }
                            .onSuccess { onFileNow(it) }.onFailure { dev.remotecontrol.state.Store.fail("Couldn't save the file", it) }
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false // the page's own frames (designs, the live app)
                    val u = request.url
                    if (u.host == Uri.parse(BOARD_BASE_URL).host) return false
                    if (u.scheme == "http" || u.scheme == "https") {
                        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                    return true // never navigate the board WebView away from the board
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                    pendingFiles?.onReceiveValue(null)
                    pendingFiles = callback
                    return runCatching { picker.launch("image/*") }.fold({ true }, { pendingFiles = null; false })
                }
            }
            loadDataWithBaseURL(BOARD_BASE_URL, html, "text/html", "utf-8", null)
            web = this
        }
    })
}

private fun exportDir(ctx: Context) = File(ctx.cacheDir, "exports").apply { mkdirs() }

private fun writeExport(ctx: Context, name: String, html: String): File = File(exportDir(ctx), name).apply { writeText(html) }

private fun shareHtml(ctx: Context, f: File) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/html").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Prints the HTML through a WebView print job (the system dialog offers "Save as PDF"). No scripts, no network. */
@SuppressLint("StaticFieldLeak")
private var printing: WebView? = null

private fun printHtml(ctx: Context, f: File) {
    val pm = ctx.getSystemService(Context.PRINT_SERVICE) as? android.print.PrintManager ?: return
    val w = WebView(ctx)
    w.settings.javaScriptEnabled = false
    w.settings.allowFileAccess = false
    w.settings.allowContentAccess = false
    w.settings.blockNetworkLoads = true
    w.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        override fun onPageFinished(view: WebView, url: String?) {
            val name = f.name.removeSuffix(".html")
            runCatching { pm.print(name, view.createPrintDocumentAdapter(name), null) }
                .onFailure { dev.remotecontrol.state.Store.fail("Couldn't print the board", it) }
            printing = null
        }
    }
    printing = w // keep it alive until the print job has its adapter
    w.loadDataWithBaseURL(null, f.readText(), "text/html", "utf-8", null)
}
