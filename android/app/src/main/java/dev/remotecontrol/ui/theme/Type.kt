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

/** Type scale: 11 / 11.5 / 12.5 / 13 / 16 / 22 sp. Sentence case everywhere. */
object RcType {
    private val sans = TextStyle(fontFamily = InstrumentSans, color = Rc.text)
    val title22 = sans.copy(fontSize = 22.sp, fontWeight = FontWeight(600), letterSpacing = (-0.02).em, lineHeight = 28.sp)
    val stat26 = sans.copy(fontSize = 26.sp, fontWeight = FontWeight(600), letterSpacing = (-0.025).em)
    val sheet16 = sans.copy(fontSize = 16.sp, fontWeight = FontWeight(600), lineHeight = 22.sp)
    val body13 = sans.copy(fontSize = 13.sp, fontWeight = FontWeight(400), lineHeight = 19.sp)
    val label13 = body13.copy(fontWeight = FontWeight(500))
    val body12_5 = sans.copy(fontSize = 12.5.sp, lineHeight = 18.sp)
    val section13 = sans.copy(fontSize = 13.sp, fontWeight = FontWeight(600), color = Rc.soft)
    val small11_5 = sans.copy(fontSize = 11.5.sp, color = Rc.soft, lineHeight = 16.sp)
    val tiny11 = sans.copy(fontSize = 11.sp, color = Rc.soft, fontWeight = FontWeight(500))
    val nav10_5 = sans.copy(fontSize = 10.5.sp, fontWeight = FontWeight(500))
    val mono11 = TextStyle(fontFamily = JetBrainsMono, fontSize = 11.sp, color = Rc.text, lineHeight = 16.sp)
    val mono10 = mono11.copy(fontSize = 10.2.sp, lineHeight = 17.sp)
}
