package dev.remotecontrol.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Guards the Lucide conversion: a lost `<line>` became `M0,0L0,0`, which draws nothing (the Settings tab showed a dot). */
class IconsTest {
    @Test fun noDrawableHasEmptyPaths() {
        val dir = File("src/main/res/drawable")
        val broken = dir.listFiles { f -> f.extension == "xml" }!!.filter { "M0,0L0,0" in it.readText() }.map { it.name }.sorted()
        assertEquals(emptyList<String>(), broken)
    }
}
