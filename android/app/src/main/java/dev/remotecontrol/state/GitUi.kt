package dev.remotecontrol.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Git tab state that must survive the tab leaving the screen (opening a diff or a commit, switching tabs). */
class GitUi {
    var message by mutableStateOf("")
    var amend by mutableStateOf(false)
    var pane by mutableIntStateOf(0)
}

private val gitUis = mutableMapOf<String, GitUi>()
fun gitUi(sessionId: String): GitUi = gitUis.getOrPut(sessionId) { GitUi() }
