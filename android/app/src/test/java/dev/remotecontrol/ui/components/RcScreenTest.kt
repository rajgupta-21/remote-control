package dev.remotecontrol.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class RcScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun bottomActionStaysVisibleUnderLongContent() {
        rule.smallPhone {
            RcScreen(bottom = { RcButton("Go", modifier = Modifier.testTag("bottom-btn")) {} }) {
                LazyColumn { items(200) { Text("line $it") } }
            }
        }
        rule.onNodeWithTag("bottom-btn").assertIsDisplayed()
    }

    @Test fun bottomNeverTakesMoreThan45Percent() {
        rule.smallPhone {
            RcScreen(bottom = { Column(Modifier.fillMaxWidth().testTag("bottom")) { repeat(100) { Text("bottom $it") } } }) {
                Text("content")
            }
        }
        val root = rule.onRoot().getBoundsInRoot().height
        val bottom = rule.onNodeWithTag("bottom").getBoundsInRoot().height
        assertTrue("bottom $bottom of $root", bottom.value <= root.value * 0.45f + 1)
    }
}
