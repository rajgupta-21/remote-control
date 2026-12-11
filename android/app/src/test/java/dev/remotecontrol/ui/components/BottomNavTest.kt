package dev.remotecontrol.ui.components

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real font measurement; legacy mode fakes text widths
class BottomNavTest {
    @get:Rule val rule = createComposeRule()

    @Test fun tabsHaveEqualWidthsAndFullLabelsAtLargeFont() {
        rule.smallPhone(fontScale = 1.3f) { BottomNav(Tab.Home, onSelect = {}, knowledge = true) }
        val widths = Tab.entries.map { t ->
            val b = rule.onNodeWithTag("tab-${t.name}").getBoundsInRoot()
            assertTrue("${t.label} tab is shorter than 48dp", b.bottom - b.top >= 48.dp)
            b.right - b.left
        }
        assertTrue("tab widths differ: $widths", widths.all { (it - widths[0]).value in -1f..1f })
        Tab.entries.forEach { t ->
            val layouts = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(t.label).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val l = layouts.single()
            // fully shown = drawn at least as wide as the text needs, on one line, not ellipsized
            assertTrue("${t.label} label is cut off", l.size.width + 0.5f >= l.multiParagraph.maxIntrinsicWidth)
            assertFalse("${t.label} label is ellipsized", l.lineCount > 1 || l.isLineEllipsized(0))
        }
    }

    @Test fun knowledgeTabOnlyWhenTheComputerHasIt() {
        assertFalse(Tab.Knowledge in navTabs(knowledge = false))
        assertTrue(navTabs(knowledge = true).let { it.indexOf(Tab.Knowledge) == it.indexOf(Tab.Design) + 1 && it.last() == Tab.Settings })
        rule.smallPhone { BottomNav(Tab.Home, onSelect = {}) }
        rule.onNodeWithTag("tab-Settings").assertExists()
        rule.onNodeWithTag("tab-Knowledge").assertDoesNotExist()
    }
}
