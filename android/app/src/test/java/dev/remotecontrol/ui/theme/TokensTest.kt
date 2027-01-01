package dev.remotecontrol.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class TokensTest {
    @After fun reset() { Rc.palette = Graphite; Rc.textScale = 1f; Rc.codeSp = 11 }

    @Test fun graphiteMatchesApprovedDesign() {
        val g = Graphite
        assertEquals(Color(0xFF0E0F12), g.base)
        assertEquals(Color(0xFF17191E), g.raised)
        assertEquals(Color(0xFF1F2228), g.raised2)
        assertEquals(Color(0xFF0A0B0D), g.sunken)
        assertEquals(Color(0xFF25282F), g.hair)
        assertEquals(Color(0xFFECEDF0), g.text)
        assertEquals(Color(0xFF9A9DA8), g.soft)
        assertEquals(Color(0xFF5E626D), g.faint)
        assertEquals(Color(0xFF5B8CFF), g.accent)
        assertEquals(Color(0xFF8FB0FF), g.accentHi)
        assertEquals(Color(0xFFF2B45A), g.amber)
        assertEquals(Color(0xFF4FD08F), g.mint)
        assertEquals(Color(0xFFF07272), g.coral)
        assertEquals(Color(0xFF6FC3E8), g.sky)
        assertEquals(Color(0xFFC792EA), g.synKeyword)
        assertEquals(Color(0xFFA5D6A7), g.synString)
        assertEquals(Color(0xFF82AAFF), g.synFunction)
        assertEquals(Color(0xFFF78C6C), g.synNumber)
        assertEquals(Color(0xFFFFCB6B), g.synType)
    }

    @Test fun paperMatchesApprovedDesign() {
        val p = Paper
        assertEquals(Color(0xFFF7F6F3), p.base)
        assertEquals(Color(0xFFFFFFFF), p.raised)
        assertEquals(Color(0xFFF0EFEB), p.raised2)
        assertEquals(Color(0xFFEFEEEA), p.sunken)
        assertEquals(Color(0xFFE6E4DE), p.hair)
        assertEquals(Color(0xFF1A1B1E), p.text)
        assertEquals(Color(0xFF5F6168), p.soft)
        assertEquals(Color(0xFF9A9CA3), p.faint)
        assertEquals(Color(0xFF2F62F5), p.accent)
        assertEquals(Color(0xFFC27C12), p.amber)
        assertEquals(Color(0xFF1E9E62), p.mint)
        assertEquals(Color(0xFFD64545), p.coral)
        assertEquals(Color(0xFF8A3FD1), p.synKeyword)
    }

    @Test fun tokensFollowThePalette() {
        Rc.palette = Paper
        assertEquals(Paper.base, Rc.base)
        assertEquals(Paper.text, RcType.body13.color)
        Rc.palette = Graphite
        assertEquals(Graphite.base, Rc.base)
    }

    @Test fun textAndCodeSizeScale() {
        Rc.textScale = TextSize.large.scale
        assertEquals((15 * 1.12f).sp, RcType.body13.fontSize)
        Rc.codeSp = 12
        assertEquals(13.5.sp, RcType.mono11.fontSize)
    }

    @Test fun layoutTokens() {
        assertEquals(16.dp, Rc.gutter) // on the 4/8 grid (was 18)
        assertEquals(16.dp, Rc.groupRadius)
        assertEquals(12.dp, Rc.controlRadius)
        assertEquals(16.dp, Rc.icon)
    }

    @Test fun readableTypeScale() {
        assertEquals(15f, RcType.body13.fontSize.value)
        assertEquals(13f, RcType.small11_5.fontSize.value)
        assertEquals(12f, RcType.nav10_5.fontSize.value)
        assertEquals(12.5f, RcType.mono11.fontSize.value) // code size setting at its default (11) + 1.5
    }

    @Test fun spacingStepsAreOnTheFourGrid() {
        assertEquals(listOf(4f, 8f, 12f, 16f, 24f), listOf(Rc.space.xs, Rc.space.s, Rc.space.m, Rc.space.l, Rc.space.xl).map { it.value })
    }

    /** Seen in a picture of the light theme: nobody could tell which part of a switch was chosen. */
    @Test fun theChosenPartOfASwitchCanBeSeenInEveryTheme() {
        val before = Rc.palette
        try {
            for (p in listOf(Graphite, Paper)) {
                Rc.palette = p
                fun sum(c: androidx.compose.ui.graphics.Color) = (c.red + c.green + c.blue) * 255
                org.junit.Assert.assertTrue("dark=${p.dark}", kotlin.math.abs(sum(Rc.chosen) - sum(Rc.sunken)) > 30)
            }
        } finally { Rc.palette = before }
    }
}
