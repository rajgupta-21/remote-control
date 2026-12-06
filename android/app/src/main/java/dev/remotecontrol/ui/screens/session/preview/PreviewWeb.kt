package dev.remotecontrol.ui.screens.session.preview

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.remotecontrol.model.PreviewInfo
import org.json.JSONObject

/** Commands from the Preview toolbar to the page, and messages back. The WebView fills these in. */
class WebHooks {
    var reload: () -> Unit = {}
    var inspect: (Boolean) -> Unit = {}
    /** null = the phone's own width; otherwise a CSS layout width (768, 1280). */
    var width: (Int?) -> Unit = {}
    var capture: () -> Bitmap? = { null }
    var onMessage: (String) -> Unit = {}
    /** Run JavaScript in the page; [done] gets the result (or the error) as text. */
    var eval: (String, (String) -> Unit) -> Unit = { _, done -> done("page not ready") }
}

/** The real page: cookie set for the preview host, hook script at document start, messages through "rcBridge". */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewWeb(p: PreviewInfo, hooks: WebHooks, modifier: Modifier = Modifier) {
    val origin = Uri.parse(p.url).let { "${it.scheme}://${it.host}" }
    AndroidView(modifier = modifier, factory = { ctx ->
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            val script = ctx.assets.open("preview-hook.js").bufferedReader().use { it.readText() }
            val hooked = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
            if (hooked) {
                WebViewCompat.addDocumentStartJavaScript(this, script, setOf(origin))
                WebViewCompat.addWebMessageListener(this, "rcBridge", setOf(origin)) { _, msg, _, _, _ -> msg.data?.let { d -> post { hooks.onMessage(d) } } }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (!hooked) {
                        val level = when (m.messageLevel()) { ConsoleMessage.MessageLevel.ERROR -> "error"; ConsoleMessage.MessageLevel.WARNING -> "warn"; else -> "log" }
                        hooks.onMessage(JSONObject().put("type", "console").put("level", level).put("args", org.json.JSONArray().put(m.message())).put("source", m.sourceId()).put("line", m.lineNumber()).toString())
                    }
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { if (!hooked) view.evaluateJavascript(script, null) }
                private var retries = 0
                // A brand-new tunnel address can take a few seconds to resolve: retry instead of leaving an error page.
                override fun onReceivedError(view: WebView, req: android.webkit.WebResourceRequest, err: android.webkit.WebResourceError) {
                    if (!req.isForMainFrame || retries >= 15) return
                    if (err.errorCode !in setOf(ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_TIMEOUT, ERROR_IO)) return
                    retries++
                    view.loadData("<body style='background:#111;color:#999;font:15px sans-serif;padding:24px'>Connecting to the preview…</body>", "text/html", "utf-8")
                    view.postDelayed({ view.loadUrl(p.url) }, 2_000)
                }
                override fun onPageFinished(view: WebView, url: String?) { if (url == p.url || url?.startsWith(p.url) == true) retries = 0 }
            }
            CookieManager.getInstance().setCookie(p.url, "rc_preview=${p.cookie}; Path=/; Secure; HttpOnly; SameSite=Lax")
            CookieManager.getInstance().flush()
            hooks.reload = { reload() }
            hooks.eval = { code, done ->
                val wrapped = "(function(){try{var r=eval(" + org.json.JSONObject.quote(code) + ");try{return typeof r==='string'?r:JSON.stringify(r,null,1)}catch(e){return String(r)}}catch(e){return 'Uncaught '+e}})()"
                evaluateJavascript(wrapped) { v -> done(runCatching { org.json.JSONTokener(v).nextValue().toString() }.getOrDefault(v ?: "undefined")) }
            }
            hooks.inspect = { on -> evaluateJavascript("window.__rcInspect && window.__rcInspect($on)", null) }
            hooks.width = { w ->
                evaluateJavascript(if (w == null) "localStorage.removeItem('__rcWidth')" else "localStorage.setItem('__rcWidth','$w')") { reload() }
            }
            hooks.capture = {
                if (width == 0 || height == 0) null
                else Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
            }
            loadUrl(p.url)
        }
    }, update = { })
    DisposableEffect(p.previewId) { onDispose { } }
}
