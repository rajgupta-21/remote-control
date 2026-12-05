package dev.remotecontrol.voice

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.ui.components.ChatComposer
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

class FakeVoice(override val available: Boolean = true, private val finalOnStop: String = "") : VoiceEngine {
    var listener: VoiceListener? = null
    override fun needsPermission() = false
    override fun start(l: VoiceListener) { listener = l }
    override fun stop() { listener?.final(finalOnStop) }
    var cancelled = false
    override fun cancel() { listener = null; cancelled = true }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class VoiceComposerTest {
    @get:Rule val rule = createComposeRule()
    private var value by mutableStateOf("")
    private var sent = 0

    private var shown by mutableStateOf(true)
    private fun show(engine: VoiceEngine, canSend: Boolean = true) = rule.smallPhone {
        CompositionLocalProvider(LocalVoice provides engine) {
            if (shown) ChatComposer(value, { value = it }, "Message", canSend && value.isNotBlank(), { sent++ }, emptyList(), {}, {})
        }
    }

    @Test fun longPressWithNothingHeardSendsNothing() {
        show(FakeVoice(finalOnStop = ""))
        rule.onNodeWithContentDescription("Voice input").performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals("", value); assertEquals(0, sent)
    }

    @Test fun longPressWhenSendingIsNotAllowedKeepsTheTextUnsent() {
        show(FakeVoice(finalOnStop = "ship it"), canSend = false)
        rule.onNodeWithContentDescription("Voice input").performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals("ship it", value); assertEquals(0, sent)
    }

    @Test fun leavingTheScreenWhileListeningStopsTheMic() {
        val f = FakeVoice()
        show(f)
        rule.onNodeWithContentDescription("Voice input").performClick()
        rule.runOnIdle { shown = false }
        rule.waitForIdle()
        assertTrue(f.cancelled)
    }

    @Test fun partialsShowAndCheckInsertsAfterWhatWasTyped() {
        val f = FakeVoice(); value = "existing"
        show(f)
        rule.onNodeWithContentDescription("Voice input").performClick()
        rule.runOnIdle { f.listener!!.partial("hello wor") }
        rule.onNodeWithText("hello wor").assertIsDisplayed()
        rule.runOnIdle { f.listener!!.final("hello world") }
        rule.onNodeWithContentDescription("Insert").performClick()
        assertEquals("existing hello world", value); assertEquals(0, sent)
    }

    @Test fun longPressSpeaksAndSends() {
        val f = FakeVoice(finalOnStop = "ship it")
        show(f)
        rule.onNodeWithContentDescription("Voice input").performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals("ship it", value); assertEquals(1, sent)
    }

    @Test fun anErrorKeepsTheTextAndSaysSo() {
        val f = FakeVoice(); value = "typed"
        show(f)
        rule.onNodeWithContentDescription("Voice input").performClick()
        rule.runOnIdle { f.listener!!.error("No speech heard") }
        rule.onNodeWithText("No speech heard", substring = true).assertIsDisplayed()
        assertEquals("typed", value)
    }

    @Test fun noRecognizerNoMic() {
        show(FakeVoice(available = false))
        assertTrue(rule.onAllNodesWithContentDescription("Voice input").fetchSemanticsNodes().isEmpty())
    }
}
