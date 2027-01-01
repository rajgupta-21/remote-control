package dev.remotecontrol.ui.screens.session.browser

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.BrowserDialog
import dev.remotecontrol.model.BrowserField
import dev.remotecontrol.model.BrowserStep
import dev.remotecontrol.model.Event
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** A page of the given size, with a few blocks on it so that pictures of the screen show something. */
fun pageFrame(w: Int = 390, h: Int = 700, mark: Mark? = null): Frame {
    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(b).apply { drawColor(0xFFF6F7FB.toInt()) }
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    fun block(x: Float, y: Float, x2: Float, y2: Float, color: Long) { p.color = color.toInt(); c.drawRoundRect(x * w, y * h, x2 * w, y2 * h, 12f, 12f, p) }
    block(0f, 0f, 1f, .08f, 0xFF1E2A44); block(.06f, .12f, .94f, .42f, 0xFFB9C7E6); block(.06f, .46f, .7f, .5f, 0xFF3A4660); block(.06f, .53f, .9f, .56f, 0xFFA7B0C2); block(.06f, .58f, .8f, .61f, 0xFFA7B0C2); block(.06f, .68f, .94f, .76f, 0xFF2F6FED)
    return Frame(ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(), w.toFloat(), h.toFloat(), mark)
}
class FakeBrowser(private val first: Frame? = pageFrame(), var field: BrowserField = BrowserField(), var refuse: Exception? = null, private val list: List<BrowserStep> = emptyList()) : BrowserSource {
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    val flow = MutableSharedFlow<Frame>(extraBufferCapacity = 4)
    override fun pictures(id: String) = flow
    override suspend fun watch(id: String, ratio: Float) { refuse?.let { throw it }; calls += "watch"; first?.let { flow.emit(it) } }
    override fun unwatch(id: String) { calls += "unwatch" }
    override suspend fun fit(ratio: Float) { calls += "fit" }
    override suspend fun got() { calls += "got" }
    override suspend fun control(id: String, take: Boolean) { calls += if (take) "take" else "give" }
    override suspend fun tap(id: String, x: Float, y: Float): BrowserField { calls += "tap %.2f %.2f".format(java.util.Locale.US, x, y); return field }
    override suspend fun scroll(id: String, x: Float, y: Float, pages: Float) { calls += "scroll ${if (pages > 0) "down" else "up"}" }
    override suspend fun type(id: String, text: String) { calls += "type $text" }
    override suspend fun key(id: String, key: String): BrowserField { calls += "key $key"; return BrowserField() }
    override suspend fun press(id: String, what: String) { calls += what }
    override suspend fun answer(id: String, ok: Boolean) { calls += "answer $ok" }
    override suspend fun steps(id: String) = list
    override suspend fun stepPicture(id: String, n: Int): ImageBitmap? = null
    override suspend fun close(id: String) { calls += "close" }
    override suspend fun clear() { calls += "clear-data" }
    fun count(c: String) = calls.toList().count { it == c }
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowserScreenTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private var view by mutableStateOf<Event.Browser?>(Event.Browser(open = true, site = "shop.test", title = "Shop", step = BrowserStep(1, "Opened shop.test")))
    private var online by mutableStateOf(true)
    private var left = 0

    private fun show(f: FakeBrowser, takeOver: Boolean = false) {
        rule.smallPhone { BrowserScreen("s1", view, Event.Browser(why = "Nobody used it for a while."), "Claude", online, onBack = { left++ }, takeOver = takeOver, source = f) }
    }
    private fun until(what: () -> Boolean) = rule.waitUntil(5_000) { what() }
    private fun picture() = until { rule.onAllNodesWithTag("live-picture").fetchSemanticsNodes().isNotEmpty() }
    private fun you() { view = view!!.copy(control = "you"); rule.waitForIdle() }

    @Test fun picturesComeOnlyWhileThePageIsInFront() {
        val f = FakeBrowser()
        show(f); picture()
        until { f.count("got") == 1 }
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED) // the phone is locked, or another app is opened
        until { f.count("unwatch") == 1 }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        until { f.count("watch") == 2 }
    }

    @Test fun afterAConnectionLossTheLastPictureStaysAndTheViewStartsAgain() {
        val f = FakeBrowser()
        show(f); picture()
        online = false
        until { f.count("unwatch") == 1 }
        rule.onNodeWithTag("live-picture").assertIsDisplayed()
        rule.onNodeWithText("Reconnecting… This picture is from", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("control").assertIsNotEnabled()
        online = true
        until { f.count("watch") == 2 }
    }

    @Test fun aRefusedLiveViewSaysSoAndCanBeTriedAgain() {
        val f = FakeBrowser(refuse = RcException("internal", "connect ECONNRESET 10.0.0.1"))
        show(f)
        until { rule.onAllNodesWithText("The live view could not be loaded").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, rule.onAllNodesWithText("10.0.0.1", substring = true).fetchSemanticsNodes().size)
        f.refuse = null
        rule.onNodeWithText("Retry").performClick()
        picture()
    }

    @Test fun watchingNeverTouchesThePage() {
        val f = FakeBrowser()
        show(f); picture()
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); up() }
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); moveBy(Offset(0f, -200f)); up() }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), f.calls.filter { it.startsWith("tap") || it.startsWith("scroll") })
        rule.onNodeWithText("Take over").performClick()
        until { f.count("take") == 1 }
    }

    @Test fun inControlAFingerTapsAndScrollsAndTheLockStopsIt() {
        val f = FakeBrowser()
        show(f); picture(); you()
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); up() }
        until { f.count("tap 0.50 0.50") == 1 }
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); moveBy(Offset(0f, -100f)); moveBy(Offset(0f, -100f)); up() }
        until { f.count("scroll down") >= 1 }
        val before = f.calls.size
        rule.onNodeWithTag("lock").performClick()
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); up() }
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); moveBy(Offset(0f, -200f)); up() }
        rule.waitForIdle()
        assertEquals(f.calls.drop(before).toString(), before, f.calls.size)
        rule.onNodeWithText("Hand back").performClick()
        until { f.count("give") == 1 }
    }

    @Test fun aSecretFieldHidesWhatIsTyped() {
        val f = FakeBrowser(field = BrowserField("secret", "Password"))
        show(f); picture(); you()
        rule.onNodeWithTag("live-picture").performTouchInput { down(center); up() }
        until { rule.onAllNodesWithTag("type-here").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("The agent never sees this.").assertExists()
        rule.onNodeWithTag("type-here").performTextInput("hunter2")
        assertEquals(0, rule.onAllNodesWithText("hunter2").fetchSemanticsNodes().count { n -> n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Password) == null })
        rule.onNodeWithContentDescription("Put in the page").performClick()
        until { f.count("type hunter2") == 1 }
        rule.onNodeWithText("Press Enter").performClick()
        until { f.count("key Enter") == 1 }
        until { rule.onAllNodesWithTag("type-here").fetchSemanticsNodes().isEmpty() } // the page went on
    }

    @Test fun takeOverFromTheChatTakesControlAtOnce() {
        val f = FakeBrowser()
        show(f, takeOver = true)
        until { f.count("take") == 1 }
    }

    @Test fun aQuestionOfThePageIsAnsweredOnlyByWhoeverHasControl() {
        val f = FakeBrowser()
        view = view!!.copy(dialog = BrowserDialog("Leave this page?", true))
        show(f); picture()
        assertEquals(0, rule.onAllNodesWithText("Leave this page?").fetchSemanticsNodes().size)
        you()
        rule.onNodeWithText("Agree").performClick()
        until { f.count("answer true") == 1 }
    }

    @Test fun backLeavesLandscapeFirstAndThenThePage() {
        val f = FakeBrowser()
        show(f); picture()
        rule.onNodeWithTag("landscape").performClick()
        rule.waitForIdle()
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, rule.activity.requestedOrientation)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle()
        assertEquals(0, left)
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, rule.activity.requestedOrientation)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle()
        assertEquals(1, left)
    }

    @Test fun aClosedBrowserSaysWhy() {
        show(FakeBrowser()); picture()
        view = null
        rule.waitForIdle()
        rule.onNodeWithText("Nobody used it for a while.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Back to chat").performClick()
        assertEquals(1, left)
    }

    @Test fun clearingTheLoginsAsksFirst() {
        val f = FakeBrowser()
        show(f); picture()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Clear browser data").performClick()
        assertFalse("clear-data" in f.calls)
        rule.onNodeWithText("Clear").performClick()
        until { f.count("clear-data") == 1 }
        assertTrue(f.count("close") == 0)
    }
}
