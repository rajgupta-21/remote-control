package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.model.QField
import dev.remotecontrol.model.QOption
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionLogicTest {
    private val db = QField("q0", "Which database?", header = "Database", options = listOf(QOption("Redis", "Redis", "Fast"), QOption("SQLite", "SQLite")), customKey = "q0_custom")
    private val checks = QField("q1", "Which checks?", header = "Checks", multi = true, options = listOf(QOption("Unit", "Unit"), QOption("Lint", "Lint")), customKey = "q1_custom")

    @Test fun singleChoiceIsAnsweredByAPick() {
        assertFalse(answered(db, null))
        assertTrue(answered(db, QAnswer(setOf("Redis"))))
        assertFalse(answered(db, QAnswer(setOf(CUSTOM))))
        assertTrue(answered(db, QAnswer(setOf(CUSTOM), custom = "Postgres")))
    }

    @Test fun valuesUseOptionValuesAndTheCustomCompanionField() {
        val v = answerValues(listOf(db, checks), mapOf("q0" to QAnswer(setOf(CUSTOM), "Postgres"), "q1" to QAnswer(setOf("Unit", "Lint"))))
        assertEquals(buildJsonObject { put("q0_custom", "Postgres"); put("q1", JsonArray(listOf(JsonPrimitive("Unit"), JsonPrimitive("Lint")))) }, v)
        val w = answerValues(listOf(db), mapOf("q0" to QAnswer(setOf("SQLite"))))
        assertEquals(buildJsonObject { put("q0", "SQLite") }, w)
    }

    @Test fun oneSingleChoiceQuestionSendsOnTap() {
        assertTrue(sendsOnTap(listOf(db)))
        assertFalse(sendsOnTap(listOf(checks)))
        assertFalse(sendsOnTap(listOf(db, checks)))
    }

    @Test fun trailingQuestionFindsTheLastParagraphQuestion() {
        assertEquals("Should I also update the API docs?", trailingQuestion("Done — tests pass.\n\nShould I also update the API docs?"))
        assertEquals("Want me to push?", trailingQuestion("All set. Want me to push?  "))
        assertNull(trailingQuestion("All good."))
        assertNull(trailingQuestion("Is it?\n\nDone."))
        assertNull(trailingQuestion("```\nwhy?\n```"))
    }
}
