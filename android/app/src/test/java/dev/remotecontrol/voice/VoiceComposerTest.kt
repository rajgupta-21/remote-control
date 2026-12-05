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
    override fun cancel() { listener = null }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class VoiceComposerTest {
    @get:Rule val rule = createComposeRule()
    private var value by mutableStateOf("")
    private var sent = 0

    private fun show(engine: VoiceEngine) = rule.smallPhone {
        CompositionLocalProvider(LocalVoice provides engine) {
            ChatComposer(value, { value = it }, "Message", value.isNotBlank(), { sent++ }, emptyList(), {}, {})
        }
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
