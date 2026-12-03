package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.remotecontrol.model.AppState
import dev.remotecontrol.ui.components.EmptyState
import dev.remotecontrol.ui.components.TopBar
import dev.remotecontrol.ui.theme.Rc

@Composable
fun SessionScreen(state: AppState, id: String, onBack: () -> Unit) {
    val s = state.sessions[id]
    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) {
        TopBar(s?.summary?.title ?: "Session", onBack = onBack)
        EmptyState("Loading…")
    }
}
