package dev.remotecontrol.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** One complete set of colours. The app switches between them at runtime (Settings → Theme). */
data class RcPalette(
    val base: Color, val raised: Color, val raised2: Color, val sunken: Color, val hair: Color,
    val text: Color, val soft: Color, val faint: Color,
    val accent: Color, val accentHi: Color, val accentWash: Color, val onAccent: Color,
    val amber: Color, val amberWash: Color, val mint: Color, val mintWash: Color, val coral: Color, val coralWash: Color, val sky: Color,
    /** Topics in the knowledge graph. */
    val violet: Color,
    val synKeyword: Color, val synString: Color, val synFunction: Color, val synNumber: Color, val synType: Color,
    val scrim: Color, val dark: Boolean,
)

/** Graphite · azure — the approved default. */
val Graphite = RcPalette(
    base = Color(0xFF0E0F12), raised = Color(0xFF17191E), raised2 = Color(0xFF1F2228), sunken = Color(0xFF0A0B0D), hair = Color(0xFF25282F),
    text = Color(0xFFECEDF0), soft = Color(0xFF9A9DA8), faint = Color(0xFF5E626D),
    accent = Color(0xFF5B8CFF), accentHi = Color(0xFF8FB0FF), accentWash = Color(0x245B8CFF), onAccent = Color.White,
    amber = Color(0xFFF2B45A), amberWash = Color(0x21F2B45A), mint = Color(0xFF4FD08F), mintWash = Color(0x1F4FD08F),
    coral = Color(0xFFF07272), coralWash = Color(0x1FF07272), sky = Color(0xFF6FC3E8), violet = Color(0xFFB39CF0),
    synKeyword = Color(0xFFC792EA), synString = Color(0xFFA5D6A7), synFunction = Color(0xFF82AAFF), synNumber = Color(0xFFF78C6C), synType = Color(0xFFFFCB6B),
    scrim = Color(0x99050608), dark = true,
)

/** Paper — the light theme. */
val Paper = RcPalette(
    base = Color(0xFFF7F6F3), raised = Color(0xFFFFFFFF), raised2 = Color(0xFFF0EFEB), sunken = Color(0xFFEFEEEA), hair = Color(0xFFE6E4DE),
    text = Color(0xFF1A1B1E), soft = Color(0xFF5F6168), faint = Color(0xFF9A9CA3),
    accent = Color(0xFF2F62F5), accentHi = Color(0xFF2F62F5), accentWash = Color(0x1A2F62F5), onAccent = Color.White,
    amber = Color(0xFFC27C12), amberWash = Color(0x1FC27C12), mint = Color(0xFF1E9E62), mintWash = Color(0x1A1E9E62),
    coral = Color(0xFFD64545), coralWash = Color(0x1AD64545), sky = Color(0xFF2B8FC2), violet = Color(0xFF7C5CD6),
    synKeyword = Color(0xFF8A3FD1), synString = Color(0xFF2E7D32), synFunction = Color(0xFF1F5FD1), synNumber = Color(0xFFC2410C), synType = Color(0xFFA16207),
    scrim = Color(0x66101114), dark = false,
)

enum class ThemePref { graphite, paper, system }
enum class TextSize(val scale: Float) { small(0.92f), default(1f), large(1.12f) }

/**
 * Design tokens. Colours read the current [palette] (Compose state), so switching theme re-colours everything.
 * Use these, never raw colours.
 */
object Rc {
    var palette: RcPalette by mutableStateOf(Graphite)
    var textScale: Float by mutableFloatStateOf(1f)
    var codeSp: Int by mutableIntStateOf(11)

    // surfaces
    val base get() = palette.base
    val raised get() = palette.raised
    val raised2 get() = palette.raised2
    val sunken get() = palette.sunken
    /** The chosen part of a switch that stands on [sunken]. In the light theme [raised2] is nearly the same grey, so it is white there. */
    val chosen get() = if (palette.dark) palette.raised2 else palette.raised
    val hair get() = palette.hair
    val scrim get() = palette.scrim

    // text
    val text get() = palette.text
    val soft get() = palette.soft
    val faint get() = palette.faint

    // accent — only for live things and things you tap
    val accent get() = palette.accent
    val accentHi get() = palette.accentHi
    val accentWash get() = palette.accentWash
    val onAccent get() = palette.onAccent

    // status
    val amber get() = palette.amber // needs you
    val amberWash get() = palette.amberWash
    val mint get() = palette.mint // done / added
    val mintWash get() = palette.mintWash
    val coral get() = palette.coral // failed / removed
    val coralWash get() = palette.coralWash
    val sky get() = palette.sky // info
    val violet get() = palette.violet // knowledge topics

    // syntax
    val keyword get() = palette.synKeyword
    val synString get() = palette.synString
    val synFunction get() = palette.synFunction
    val synNumber get() = palette.synNumber
    val synType get() = palette.synType

    // layout
    val gutter = 16.dp
    val groupRadius = 16.dp
    val controlRadius = 12.dp
    val sheetRadius = 22.dp
    val icon = 16.dp
    val iconStroke = 1.6.dp
    val itemPadV = 12.dp
    val itemPadH = 16.dp
    /** Spacing steps on the 4/8 grid; use these instead of one-off dp values. */
    val space = Space
}

object Space { val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 24.dp }
