package dev.remotecontrol.ui.theme

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer

/** Shared motion: durations, a soft spring, press feedback and haptics. Everything respects "remove animations". */
object Motion {
    const val FAST = 120
    const val MED = 200
    const val SLOW = 320
    val soft = spring<Float>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
}

/** Haptic patterns; [enabled] follows Settings → Haptics. */
object Haptics {
    @Volatile var enabled = true
    /** Toggles, segment changes, small selections. */
    fun tick(v: View) { if (enabled) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    /** Allow / Deny, sending, confirming. */
    fun confirm(v: View) { if (enabled) v.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY) }
    /** Destructive or refused actions. */
    fun reject(v: View) { if (enabled) v.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS) }
    /** Long-press menus. */
    fun long(v: View) { if (enabled) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
}

/** Shrinks slightly while pressed (0.97), springing back — the app's tactile "press". */
fun Modifier.pressScale(source: MutableInteractionSource, scale: Float = 0.97f): Modifier = composed {
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) scale else 1f, Motion.soft, label = "press")
    graphicsLayer { scaleX = s; scaleY = s }
}
