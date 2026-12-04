package dev.remotecontrol.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.remotecontrol.ui.theme.Rc

/** Slide-up sheet with the design's grab handle and 26 dp top radius. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RcSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Rc.raised,
        scrimColor = Color(0x99050608),
        shape = RoundedCornerShape(topStart = Rc.sheetRadius, topEnd = Rc.sheetRadius),
        dragHandle = { Box(Modifier.padding(top = 10.dp).size(34.dp, 4.dp).clip(RoundedCornerShape(4.dp)).background(Rc.hair)) },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Rc.gutter).padding(top = 14.dp, bottom = 20.dp).navigationBarsPadding().imePadding(), content = content)
    }
}
