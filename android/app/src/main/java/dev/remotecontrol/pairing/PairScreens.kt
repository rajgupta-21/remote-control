package dev.remotecontrol.pairing

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.ui.components.RcButton
import dev.remotecontrol.ui.components.AppMark
import dev.remotecontrol.ui.components.ButtonKind
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcType
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/** Camera QR scan. Falls back to manual entry if the camera is refused. */
@Composable
fun ScanScreen(onPaired: (Pairing) -> Unit, onManual: () -> Unit, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var error by remember { mutableStateOf<String?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; if (!ok) onManual() }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) {
        TopBar(title = "Pair a computer", onBack = onBack)
        Column(Modifier.padding(horizontal = Rc.gutter), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            AppMark(56.dp)
            Spacer(Modifier.height(14.dp))
            Text("Run rc pair on your computer and point the camera at the code.", style = RcType.body13.copy(color = Rc.soft), textAlign = TextAlign.Center)
            Spacer(Modifier.height(28.dp))
            Box(Modifier.size(240.dp).clip(RoundedCornerShape(22.dp)).border(2.dp, Rc.accent, RoundedCornerShape(22.dp)).background(Rc.sunken)) {
                if (granted) CameraPreview { text ->
                    parsePairing(text).onSuccess(onPaired).onFailure { error = it.message }
                }
            }
            Spacer(Modifier.height(16.dp))
            error?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral)) }
        }
        Spacer(Modifier.weight(1f))
        Column(Modifier.padding(Rc.gutter)) {
            RcButton("Enter code instead", ButtonKind.Ghost, Modifier.fillMaxWidth(), onClick = onManual)
        }
    }
}

@Composable
private fun CameraPreview(onText: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    var done by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            val view = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val future = ProcessCameraProvider.getInstance(c)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor, QrAnalyzer { text ->
                    if (!done) view.post { if (!done) { onText(text); if (parsePairing(text).isSuccess) done = true } }
                })
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }, ContextCompat.getMainExecutor(ctx))
            view
        },
    )
}

/** Paste the text `rc pair` prints. */
@Composable
fun ManualPairScreen(onPaired: (Pairing) -> Unit, onBack: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) {
        TopBar(title = "Enter code", onBack = onBack)
        Column(Modifier.padding(horizontal = Rc.gutter), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Paste the line that starts with {\"v\":2 from rc pair.", style = RcType.body13.copy(color = Rc.soft))
            BasicTextField(
                value = text,
                onValueChange = { text = it; error = null },
                textStyle = RcType.mono11,
                cursorBrush = SolidColor(Rc.accent),
                modifier = Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(Rc.controlRadius)).background(Rc.sunken).padding(12.dp),
            )
            error?.let { Text(it, style = RcType.small11_5.copy(color = Rc.coral)) }
            RcButton("Pair", ButtonKind.Primary, Modifier.fillMaxWidth(), enabled = text.isNotBlank()) {
                scope.launch { parsePairing(text).onSuccess(onPaired).onFailure { error = it.message } }
            }
        }
    }
}
