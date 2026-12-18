package dev.remotecontrol.ui.theme

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.remotecontrol.R

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, w: Int) =
    Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val InstrumentSans = FontFamily(
    variable(R.font.instrument_sans, 400),
    variable(R.font.instrument_sans, 500),
    variable(R.font.instrument_sans, 600),
)
val JetBrainsMono = FontFamily(
    variable(R.font.jetbrains_mono, 400),
    variable(R.font.jetbrains_mono, 500),
)

/**
 * Type scale (board "App restructure + branding", screen 9): 12 / 13 / 15 / 17 / 24 sp × the text-size setting, so the
 * app reads at arm's length. The names are the old ones so call sites stay put; the sizes are what they say in the KDoc.
 * Code follows the code-size setting (+1.5 sp). Sentence case everywhere.
 */
object RcType {
    private fun sp(v: Float) = (v * Rc.textScale).sp
    private val sans get() = TextStyle(fontFamily = InstrumentSans, color = Rc.text)
    /** 24 sp screen titles. */
    val title22 get() = sans.copy(fontSize = sp(24f), fontWeight = FontWeight(600), letterSpacing = (-0.02).em, lineHeight = sp(30f))
    val stat26 get() = sans.copy(fontSize = sp(26f), fontWeight = FontWeight(600), letterSpacing = (-0.025).em)
    /** 17 sp sheet and top-bar titles. */
    val sheet16 get() = sans.copy(fontSize = sp(17f), fontWeight = FontWeight(600), lineHeight = sp(24f))
    val head14 get() = sans.copy(fontSize = sp(15f), fontWeight = FontWeight(600), lineHeight = sp(21f))
    /** 15 sp body. */
    val body13 get() = sans.copy(fontSize = sp(15f), fontWeight = FontWeight(400), lineHeight = sp(22f))
    val label13 get() = body13.copy(fontWeight = FontWeight(500))
    /** Same as [body13]; kept so older call sites compile. */
    val body12_5 get() = body13
    val section13 get() = sans.copy(fontSize = sp(13f), fontWeight = FontWeight(600), color = Rc.soft)
    /** 13 sp secondary lines. */
    val small11_5 get() = sans.copy(fontSize = sp(13f), color = Rc.soft, lineHeight = sp(18f))
    val tiny11 get() = sans.copy(fontSize = sp(12f), color = Rc.soft, fontWeight = FontWeight(500))
    /** 10.5 sp bottom-tab labels while the bar has five tabs; 12 with four. */
    val nav10_5 get() = sans.copy(fontSize = sp(10.5f), fontWeight = FontWeight(500))
    fun mono(size: Float) = TextStyle(fontFamily = JetBrainsMono, fontSize = size.sp, color = Rc.text, lineHeight = (size * 1.55f).sp)
    val mono11 get() = mono(Rc.codeSp + 1.5f)
    val mono10 get() = mono(Rc.codeSp + 0.5f)
}
