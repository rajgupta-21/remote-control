package dev.remotecontrol.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class TokensTest {
    @Test fun paletteMatchesApprovedDesign() {
        assertEquals(Color(0xFF15171F), Rc.base)
        assertEquals(Color(0xFF1C1F29), Rc.raised)
        assertEquals(Color(0xFF101219), Rc.sunken)
        assertEquals(Color(0xFF252935), Rc.hair)
        assertEquals(Color(0xFFE4E5EC), Rc.text)
        assertEquals(Color(0xFF9095A8), Rc.soft)
        assertEquals(Color(0xFF5D6275), Rc.faint)
        assertEquals(Color(0xFF7B6BFF), Rc.accent)
        assertEquals(Color(0xFFA79DFF), Rc.accentHi)
        assertEquals(Color(0xFFF0B35E), Rc.amber)
        assertEquals(Color(0xFF56D0A3), Rc.mint)
        assertEquals(Color(0xFFEF7A88), Rc.coral)
        assertEquals(Color(0xFF6FB6F2), Rc.sky)
    }

    @Test fun layoutTokens() {
        assertEquals(18.dp, Rc.gutter)
        assertEquals(16.dp, Rc.groupRadius)
        assertEquals(12.dp, Rc.controlRadius)
        assertEquals(16.dp, Rc.icon)
    }
}
