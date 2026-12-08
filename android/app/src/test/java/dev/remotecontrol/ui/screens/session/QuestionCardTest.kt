package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.QField
import dev.remotecontrol.model.QOption
import dev.remotecontrol.model.Question
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class QuestionCardTest {
    @get:Rule val rule = createComposeRule()
    private val db = QField("q0", "Which database should the cache use?", header = "Database", options = listOf(QOption("Redis", "Redis", "Fast, needs a server"), QOption("SQLite", "SQLite", "No server")), customKey = "q0_custom")
    private val checks = QField("q1", "Which checks should run?", header = "Checks", multi = true, options = listOf(QOption("Unit tests", "Unit tests"), QOption("Lint", "Lint")), customKey = "q1_custom")
    private var sent: JsonObject? = null
    private var called = false
    private fun show(vararg f: QField) = rule.smallPhone { QuestionCard(Question("r1", f.first().question, f.toList()), "Claude") { called = true; sent = it } }

    @Test fun oneQuestionNumberedOptionsSendOnTap() {
        show(db)
        rule.onNodeWithText("Claude is asking").assertIsDisplayed()
        rule.onNodeWithText("1. Redis").assertIsDisplayed()
        rule.onNodeWithText("Fast, needs a server").assertIsDisplayed()
        rule.onNodeWithText("3. Type something…").assertIsDisplayed()
        rule.onNodeWithText("2. SQLite").performClick()
        assertEquals("SQLite", sent!!["q0"]!!.jsonPrimitive.content)
    }

    @Test fun typeSomethingOpensAFieldAndSendsIt() {
        show(db)
        rule.onNodeWithText("3. Type something…").performClick()
        rule.onNodeWithTag("q-custom-q0").performTextInput("Postgres")
        rule.onNodeWithText("Send").performClick()
        assertEquals("Postgres", sent!!["q0_custom"]!!.jsonPrimitive.content)
    }

    @Test fun severalQuestionsUseTabsAndAReviewStep() {
        show(db, checks)
        rule.onNodeWithText("☐ Database").assertIsDisplayed()
        rule.onNodeWithText("1. Redis").performClick() // single choice → moves to the next question
        rule.onNodeWithText("Which checks should run?").assertIsDisplayed()
        rule.onNodeWithText("Next").assertIsNotEnabled()
        rule.onNodeWithText("[ ] 2. Lint").performClick()
        rule.onNodeWithText("[✓] 2. Lint").assertIsDisplayed()
        rule.onNodeWithText("Next").assertIsEnabled().performClick()
        rule.onNodeWithText("Review your answers").assertIsDisplayed()
        rule.onNodeWithText("☑ Checks").assertIsDisplayed()
        rule.onNodeWithText("Redis").assertIsDisplayed()
        rule.onNodeWithText("Submit answers").performClick()
        assertEquals("Redis", sent!!["q0"]!!.jsonPrimitive.content)
        assertTrue(sent!!.containsKey("q1"))
    }

    @Test fun skipDeclines() {
        show(db)
        rule.onNodeWithText("Skip").performClick()
        assertTrue(called)
        assertEquals(null, sent)
    }
}
