package dev.remotecontrol.ui.components

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class SheetTapTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aRealTapOnARowInsideTheSheetReachesTheRow() {
        var picked = ""
        var dismissed = false
        rule.smallPhone {
            RcSheet(onDismiss = { dismissed = true }, title = "Theme") {
                Group { GroupItem("Graphite", onClick = { picked = "g" }); GroupItem("Paper", divider = true, onClick = { picked = "p" }) }
            }
        }
        rule.onNodeWithText("Paper").performClick()
        assertEquals("p", picked)
        assertEquals(false, dismissed)
    }
}

