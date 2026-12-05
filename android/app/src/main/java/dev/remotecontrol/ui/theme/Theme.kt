package dev.remotecontrol.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

fun paletteFor(theme: ThemePref, systemDark: Boolean): RcPalette = when (theme) {
    ThemePref.graphite -> Graphite
    ThemePref.paper -> Paper
    ThemePref.system -> if (systemDark) Graphite else Paper
}

/** Material 3 is only a base; every component uses [Rc] and [RcType] directly. */
@Composable
fun RcTheme(theme: ThemePref = ThemePref.graphite, textSize: TextSize = TextSize.default, codeSp: Int = 11, content: @Composable () -> Unit) {
    val p = paletteFor(theme, isSystemInDarkTheme())
    Rc.palette = p
    Rc.textScale = textSize.scale
    Rc.codeSp = codeSp
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        (view.context as? Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !p.dark
                isAppearanceLightNavigationBars = !p.dark
            }
        }
    }
    val scheme = if (p.dark) {
        darkColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.base, onBackground = p.text, surface = p.raised, onSurface = p.text,
            surfaceVariant = p.sunken, onSurfaceVariant = p.soft, outline = p.hair, error = p.coral)
    } else {
        lightColorScheme(primary = p.accent, onPrimary = p.onAccent, background = p.base, onBackground = p.text, surface = p.raised, onSurface = p.text,
            surfaceVariant = p.sunken, onSurfaceVariant = p.soft, outline = p.hair, error = p.coral)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
