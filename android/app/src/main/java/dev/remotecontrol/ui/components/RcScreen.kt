package dev.remotecontrol.ui.components

import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.remotecontrol.ui.theme.Rc

/**
 * Every screen's frame: fixed header, scrolling content that takes the rest, fixed bottom bar.
 * System-bar and keyboard insets are applied here once, so a bottom bar always sits above the keyboard,
 * and it can never take more than [maxBottomFraction] of the space (its content must scroll inside).
 */
@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun RcScreen(
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit = {},
    bottom: (@Composable () -> Unit)? = null,
    maxBottomFraction: Float = 0.45f,
    /** Pull down to refresh: the indicator shows until this returns. */
    onRefresh: (suspend () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var refreshing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    BoxWithConstraints(modifier.fillMaxSize().background(Rc.base).systemBarsPadding().imePadding()) {
        val cap = maxHeight * maxBottomFraction
        Column(Modifier.fillMaxSize()) {
            header()
            if (onRefresh == null) Column(Modifier.weight(1f).fillMaxWidth(), content = content)
            else androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { refreshing = true; scope.launch { try { onRefresh() } finally { refreshing = false } } },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { Column(Modifier.fillMaxSize(), content = content) }
            if (bottom != null) Box(Modifier.fillMaxWidth().heightIn(max = cap)) { bottom() }
        }
    }
}

