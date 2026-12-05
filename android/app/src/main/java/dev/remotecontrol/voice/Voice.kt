package dev.remotecontrol.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.ContextCompat

interface VoiceListener {
    fun partial(text: String)
    fun final(text: String)
    fun error(message: String)
}

/** Speech to text. The app provides [AndroidVoice]; tests provide a fake. */
interface VoiceEngine {
    val available: Boolean
    fun needsPermission(): Boolean
    fun start(l: VoiceListener)
    /** Stop listening and deliver the final text. */
    fun stop()
    fun cancel()
}

val LocalVoice = staticCompositionLocalOf<VoiceEngine?> { null }

/** Voice settings: language tag (null = device locale) and on-device only. */
data class VoiceSettings(val language: String? = null, val onDeviceOnly: Boolean = false)

class AndroidVoice(private val ctx: Context, private val settings: () -> VoiceSettings) : VoiceEngine {
    private var rec: SpeechRecognizer? = null
    override val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(ctx)
    override fun needsPermission() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED

    override fun start(l: VoiceListener) {
        cancel()
        val s = settings()
        val r = if (s.onDeviceOnly && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        else SpeechRecognizer.createSpeechRecognizer(ctx)
        rec = r
        r.setRecognitionListener(object : RecognitionListener {
            private fun first(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            override fun onPartialResults(b: Bundle?) { first(b).takeIf { it.isNotBlank() }?.let(l::partial) }
            override fun onResults(b: Bundle?) { l.final(first(b)); release(r) }
            override fun onError(code: Int) {
                release(r)
                l.error(when (code) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is off"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice needs a connection (or turn on a downloaded language)"
                    else -> "Voice input stopped ($code)"
                })
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            s.language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        })
    }

    /** Free the recognizer (and the mic) as soon as it has delivered its result or error. */
    private fun release(r: SpeechRecognizer) { if (rec === r) { r.destroy(); rec = null } }

    override fun stop() { rec?.stopListening() }
    override fun cancel() { rec?.destroy(); rec = null }
}
