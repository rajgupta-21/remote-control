package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.PairedPhone
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class PhonesSheetTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun anotherPhoneCanBeRemovedAfterAskingButNotThisOne() {
        var phones = listOf(PairedPhone("b", "Old phone", 1, 1), PairedPhone("a", "Pixel 8", 1, 1, you = true, online = true))
        val removed = mutableListOf<String>()
        rule.smallPhone { PhonesSheet({}, load = { phones }, remove = { id -> removed += id; phones = phones.filter { it.phoneId != id } }) }
        waitFor("Old phone")
        rule.onNodeWithText("This phone").assertIsDisplayed()
        rule.onNodeWithText("Remove").performClick() // only one: this phone has none
        rule.onNodeWithText("Remove Old phone?").assertIsDisplayed()
        assertEquals(emptyList<String>(), removed)
        rule.onAllNodesWithText("Remove").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        rule.waitUntil(5_000) { removed == listOf("b") && rule.onAllNodesWithText("Old phone").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun aFailedLoadSaysSoAndCanBeTriedAgain() {
        var fail = true
        rule.smallPhone { PhonesSheet({}, load = { if (fail) throw RcException("internal", "TypeError: x") else emptyList() }, remove = {}) }
        waitFor("The phones could not be loaded")
        assertEquals(0, rule.onAllNodesWithText("TypeError", substring = true).fetchSemanticsNodes().size)
        fail = false
        rule.onNodeWithText("Retry").performClick()
        waitFor("No phone has its own key yet")
    }
}
