package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.remotecontrol.model.SlashCommand
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.theme.Rc

/** Commands the CLI advertised (ACP available_commands_update), filtered by what's typed after "/". */
@Composable
fun SlashMenu(commands: List<SlashCommand>, query: String, onPick: (SlashCommand) -> Unit) {
    val shown = commands.filter { it.name.startsWith(query.removePrefix("/"), ignoreCase = true) }.take(8)
    if (shown.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).heightIn(max = 260.dp).clip(RoundedCornerShape(Rc.groupRadius)).background(Rc.raised).verticalScroll(rememberScrollState())) {
        shown.forEachIndexed { i, c -> GroupItem("/${c.name}", subtitle = c.description, divider = i > 0, mono = true, onClick = { onPick(c) }) }
    }
}
