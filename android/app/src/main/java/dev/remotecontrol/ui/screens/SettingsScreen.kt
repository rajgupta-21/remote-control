package dev.remotecontrol.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.remotecontrol.model.AppState
import dev.remotecontrol.ui.components.ScreenTitle
import dev.remotecontrol.ui.theme.Rc

@Composable
fun SettingsScreen(state: AppState, onPair: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Rc.base).statusBarsPadding()) { ScreenTitle("Settings") }
}
