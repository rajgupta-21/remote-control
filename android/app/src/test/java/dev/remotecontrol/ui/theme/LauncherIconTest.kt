package dev.remotecontrol.ui.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The rc monogram (board "App restructure + branding", concept B): thick strokes, ink background, short launcher label. */
class LauncherIconTest {
    private fun res(p: String) = File("src/main/res/$p").readText()

    @Test fun backgroundIsInk() = assertTrue("#FF12151F" in res("drawable/ic_launcher_background.xml"))

    @Test fun foregroundIsTheRcMonogram() {
        val f = res("drawable/ic_launcher_foreground.xml")
        assertTrue("M33,72V52" in f)
        assertTrue("M80,44" in f)
        assertFalse("thin strokes vanish at launcher size", Regex("strokeWidth=\"([0-9.]+)\"").findAll(f).any { it.groupValues[1].toFloat() < 8f })
    }

    @Test fun monochromeMatchesForeground() {
        val m = res("drawable/ic_launcher_monochrome.xml")
        assertTrue("M33,72V52" in m)
        assertTrue("M80,44" in m)
        assertFalse("#FF5B8CFF" in m)
    }

    @Test fun launcherLabelIsShort() = assertTrue("<string name=\"app_name\">rc</string>" in res("values/strings.xml"))
}
