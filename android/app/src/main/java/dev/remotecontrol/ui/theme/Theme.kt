package dev.remotecontrol.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val scheme = darkColorScheme(
    primary = Rc.accent,
    onPrimary = Rc.text,
    background = Rc.base,
    onBackground = Rc.text,
    surface = Rc.raised,
    onSurface = Rc.text,
    surfaceVariant = Rc.sunken,
    onSurfaceVariant = Rc.soft,
    outline = Rc.hair,
    error = Rc.coral,
)

/** Material 3 is only a base; every component uses [Rc] and [RcType] directly. */
@Composable
fun RcTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, content = content)
}
