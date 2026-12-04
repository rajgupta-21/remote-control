package dev.remotecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.remotecontrol.ui.AppNav
import dev.remotecontrol.ui.theme.RcTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val openSession = intent?.getStringExtra(EXTRA_SESSION)
        setContent { RcTheme { AppNav(startSession = openSession) } }
    }

    companion object { const val EXTRA_SESSION = "session" }
}
