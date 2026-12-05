package dev.remotecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.first
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.AppNav
import dev.remotecontrol.ui.theme.RcTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val openSession = intent?.getStringExtra(EXTRA_SESSION)
        // Read once up front so a light-theme or large-text user never sees a frame of the defaults.
        val first = kotlinx.coroutines.runBlocking { Store.prefs.appearance.first() }
        setContent {
            val look by Store.prefs.appearance.collectAsState(initial = first)
            val voice = androidx.compose.runtime.remember {
                var current = dev.remotecontrol.voice.VoiceSettings()
                lifecycleScope.launch { Store.prefs.voice.collect { current = it } }
                dev.remotecontrol.voice.AndroidVoice(applicationContext) { current }
            }
            RcTheme(look.theme, look.textSize, look.codeSp) {
                androidx.compose.runtime.CompositionLocalProvider(dev.remotecontrol.voice.LocalVoice provides voice) { AppNav(startSession = openSession) }
            }
        }
    }

    companion object { const val EXTRA_SESSION = "session" }
}
