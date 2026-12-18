package dev.remotecontrol.ui.components

import org.junit.Assert.assertTrue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.SessionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ComponentsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun scrollTabsShowCountsAndAlertsAndSelect() {
        var picked = ""
        rule.smallPhone {
            ScrollTabs(
                tabs = listOf(TabSpec("chat", "Chat"), TabSpec("changes", "Changes", count = 4), TabSpec("git", "Git"), TabSpec("preview", "Preview", alert = true)),
                selected = "chat",
                onSelect = { picked = it },
            )
        }
        rule.onNodeWithText("4").assertIsDisplayed()
        rule.onNodeWithText("Preview").performScrollTo()
        rule.onNodeWithTag("tab-alert-preview", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Git").performClick()
        assertEquals("git", picked)
    }

    @Test fun segmentedReportsSelection() {
        var sel by mutableStateOf(0)
        rule.smallPhone { Segmented(listOf("Active", "History"), sel) { sel = it } }
        rule.onNodeWithText("History").performClick()
        assertEquals(1, sel)
    }

    @Test fun sheetKeepsItsActionPinnedUnderALongBody() {
        rule.smallPhone {
            RcSheet(onDismiss = {}, title = "New session", actions = { RcButton("Start session", modifier = Modifier.testTag("start").weight(1f)) {} }) {
                Column { repeat(100) { Text("row $it") } }
            }
        }
        rule.onNodeWithTag("start").assertIsDisplayed()
    }

    @Test fun statusDotsRender() {
        rule.smallPhone { Column { SessionState.entries.forEach { StatusDot(it, Modifier.testTag("dot-$it")) } } }
        rule.onNodeWithTag("dot-working").assertIsDisplayed()
    }

    @Test fun iconButtonsAreAtLeast48dp() {
        rule.smallPhone { IconBtn(dev.remotecontrol.R.drawable.ic_more, "More", {}, Modifier.testTag("ib")) }
        val b = rule.onNodeWithTag("ib").getBoundsInRoot()
        assertTrue(b.right - b.left >= 48.dp && b.bottom - b.top >= 48.dp)
    }

    @Test fun emptyStateOffersTheNextStep() {
        var n = 0
        rule.smallPhone { EmptyState("Nothing running", action = "Start a session", onAction = { n++ }) }
        rule.onNodeWithText("Start a session").performClick()
        assertEquals(1, n)
    }

    @Test fun statusDotCanSayWhatNeedsAttention() {
        rule.smallPhone { Column { StatusDot(SessionState.needs_you, label = true); StatusDot(SessionState.error, label = true); StatusDot(SessionState.done, label = true) } }
        rule.onNodeWithText("needs you").assertIsDisplayed()
        rule.onNodeWithText("failed").assertIsDisplayed()
    }
}
