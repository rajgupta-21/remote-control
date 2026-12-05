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

/** Type scale: 11 / 11.5 / 12.5 / 13 / 16 / 22 sp × the text-size setting; code follows the code-size setting. Sentence case everywhere. */
object RcType {
    private fun sp(v: Float) = (v * Rc.textScale).sp
    private val sans get() = TextStyle(fontFamily = InstrumentSans, color = Rc.text)
    val title22 get() = sans.copy(fontSize = sp(22f), fontWeight = FontWeight(600), letterSpacing = (-0.02).em, lineHeight = sp(28f))
    val stat26 get() = sans.copy(fontSize = sp(24f), fontWeight = FontWeight(600), letterSpacing = (-0.025).em)
    val sheet16 get() = sans.copy(fontSize = sp(16f), fontWeight = FontWeight(600), lineHeight = sp(22f))
    val head14 get() = sans.copy(fontSize = sp(14f), fontWeight = FontWeight(600), lineHeight = sp(19f))
    val body13 get() = sans.copy(fontSize = sp(13f), fontWeight = FontWeight(400), lineHeight = sp(19f))
    val label13 get() = body13.copy(fontWeight = FontWeight(500))
    val body12_5 get() = sans.copy(fontSize = sp(12.5f), lineHeight = sp(18f))
    val section13 get() = sans.copy(fontSize = sp(12f), fontWeight = FontWeight(600), color = Rc.soft)
    val small11_5 get() = sans.copy(fontSize = sp(11.5f), color = Rc.soft, lineHeight = sp(16f))
    val tiny11 get() = sans.copy(fontSize = sp(11f), color = Rc.soft, fontWeight = FontWeight(500))
    val nav10_5 get() = sans.copy(fontSize = sp(10.5f), fontWeight = FontWeight(500))
    fun mono(size: Float) = TextStyle(fontFamily = JetBrainsMono, fontSize = size.sp, color = Rc.text, lineHeight = (size * 1.55f).sp)
    val mono11 get() = mono(Rc.codeSp.toFloat())
    val mono10 get() = mono(Rc.codeSp - 0.8f)
}
