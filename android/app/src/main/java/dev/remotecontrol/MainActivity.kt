package dev.remotecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcTheme
import dev.remotecontrol.ui.theme.RcType

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            RcTheme {
                Box(Modifier.fillMaxSize().background(Rc.base).padding(Rc.gutter), contentAlignment = Alignment.Center) {
                    Text("Remote Control", style = RcType.title22)
                }
            }
        }
    }
}
