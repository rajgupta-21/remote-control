package dev.remotecontrol.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.remotecontrol.R

/** The app icon (same layers as the launcher icon), for use inside the app. */
@Composable
fun AppMark(size: Dp = 64.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.28f)), contentAlignment = androidx.compose.ui.Alignment.Center) {
        // adaptive layers are 108dp with the visible area in the middle 72dp: scale up so the mark fills the tile
        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
        Box(Modifier.size(size), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(size * 1.5f))
        }
    }
}
