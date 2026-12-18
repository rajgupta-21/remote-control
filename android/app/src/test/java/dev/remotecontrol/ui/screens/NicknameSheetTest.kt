package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NicknameSheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun savesTheTrimmedNickname() {
        var saved: String? = "unset"
        rule.smallPhone { NicknameSheet("ACCTHNLTW0603-Raj-Gupta", current = null, onDismiss = {}, onSave = { saved = it }) }
        rule.onNodeWithTag("nickname-field").performTextReplacement("  Work laptop ")
        rule.onNodeWithText("Save").performClick()
        assertEquals("Work laptop", saved)
    }

    @Test fun emptyMeansUseTheComputersName() {
        var saved: String? = "unset"
        rule.smallPhone { NicknameSheet("ACCTHNLTW0603-Raj-Gupta", current = "Work laptop", onDismiss = {}, onSave = { saved = it }) }
        rule.onNodeWithTag("nickname-field").performTextReplacement("")
        rule.onNodeWithText("Save").performClick()
        assertEquals(null, saved)
    }
}
