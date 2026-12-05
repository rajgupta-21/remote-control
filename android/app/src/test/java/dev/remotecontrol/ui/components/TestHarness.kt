package dev.remotecontrol.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.Density
import dev.remotecontrol.ui.theme.RcTheme

/** Hosts [content] like a small phone with large text (use with @Config(qualifiers = "w360dp-h640dp")). */
fun ComposeContentTestRule.smallPhone(fontScale: Float = 1.3f, content: @Composable () -> Unit) = setContent {
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { RcTheme { content() } }
}
