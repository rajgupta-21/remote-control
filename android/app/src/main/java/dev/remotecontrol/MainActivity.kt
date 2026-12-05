package dev.remotecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dev.remotecontrol.data.Appearance
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.AppNav
import dev.remotecontrol.ui.theme.RcTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val openSession = intent?.getStringExtra(EXTRA_SESSION)
        setContent {
            val look by Store.prefs.appearance.collectAsState(initial = Appearance())
            RcTheme(look.theme, look.textSize, look.codeSp) { AppNav(startSession = openSession) }
        }
    }

    companion object { const val EXTRA_SESSION = "session" }
}
