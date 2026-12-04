package dev.remotecontrol.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Midnight Indigo — the approved design tokens. Use these, never raw colors. */
object Rc {
    // surfaces
    val base = Color(0xFF15171F)
    val raised = Color(0xFF1C1F29)
    val sunken = Color(0xFF101219)
    val hair = Color(0xFF252935)

    // text
    val text = Color(0xFFE4E5EC)
    val soft = Color(0xFF9095A8)
    val faint = Color(0xFF5D6275)

    // accent — only for live things and things you tap
    val accent = Color(0xFF7B6BFF)
    val accentHi = Color(0xFFA79DFF)
    val accentWash = Color(0x217B6BFF) // 13 %
    val keyword = Color(0xFFB4A9FF) // syntax highlight

    // status
    val amber = Color(0xFFF0B35E) // needs you
    val amberWash = Color(0x1FF0B35E)
    val mint = Color(0xFF56D0A3) // done / added
    val mintWash = Color(0x1456D0A3)
    val coral = Color(0xFFEF7A88) // failed / removed
    val coralWash = Color(0x14EF7A88)
    val sky = Color(0xFF6FB6F2) // info

    // layout
    val gutter = 18.dp
    val groupRadius = 16.dp
    val controlRadius = 12.dp
    val sheetRadius = 26.dp
    val icon = 16.dp
    val iconStroke = 1.6.dp
    val itemPadV = 12.dp
    val itemPadH = 14.dp
}
