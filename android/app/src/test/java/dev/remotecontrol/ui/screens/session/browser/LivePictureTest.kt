package dev.remotecontrol.ui.screens.session.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.remotecontrol.model.BrowserStep
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.RcJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a finger on the glass lands on the page, and the line that says what is going on. */
class LivePictureTest {
    private val view = Size(400f, 800f)

    @Test fun thePictureIsAsLargeAsItFitsAndInTheMiddle() {
        fun same(want: Rect, got: Rect) = assertEquals(0f, maxOf((want.topLeft - got.topLeft).getDistance(), (want.bottomRight - got.bottomRight).getDistance()), 0.01f)
        same(Rect(0f, 300f, 400f, 500f), fitted(view, 1280f, 640f))
        same(Rect(0f, 0f, 400f, 800f), fitted(view, 390f, 780f))
    }

    @Test fun aTapIsAShareOfThePageAlsoWhenZoomed() {
        val at = fitted(view, 1280f, 640f)
        assertEquals(Offset(0.5f, 0.5f), Zoom().share(Offset(200f, 400f), at))
        assertNull("beside the picture", Zoom().share(Offset(200f, 100f), at))
        // twice as large around the middle: the point 100 px right of it is 50 px of the unzoomed picture away
        val z = Zoom().by(view, Offset(200f, 400f), 2f, Offset.Zero)
        assertEquals(Offset(0.625f, 0.5f), z.share(Offset(300f, 400f), at))
    }

    @Test fun zoomStaysBetweenOneAndFiveAndNeverLeavesThePicture() {
        assertEquals(Zoom(), Zoom().by(view, Offset(10f, 10f), 0.2f, Offset(50f, 50f)))
        val z = Zoom().by(view, Offset(200f, 400f), 100f, Offset(-9_999f, 9_999f))
        assertEquals(5f, z.scale)
        assertEquals(Offset(-1_600f, 0f), z.offset)
    }

    @Test fun aPictureWithoutASizeIsIgnored() {
        fun of(j: String) = frameOf(RcJson.parseToJsonElement(j).jsonObject, ByteArray(1))
        assertNull(of("{}")); assertNull(of("""{"w":0,"h":10}"""))
        assertEquals(Mark(0.5f, 0.25f, 3), of("""{"w":390,"h":700,"mark":{"x":0.5,"y":0.25,"n":3}}""")!!.mark)
        assertNull(of("""{"w":390,"h":700,"mark":{}}""")!!.mark)
    }

    @Test fun theLineSaysWhoIsDoingWhat() {
        val v = Event.Browser(open = true, site = "shop.test", step = BrowserStep(1, "Tapped “Buy”"))
        assertEquals("Tapped “Buy”", browserLine(v, "Claude", true, null))
        assertEquals("Starting…", browserLine(v.copy(step = null), "Claude", true, null))
        assertEquals("Claude asks you: Log in", browserLine(v.copy(ask = "Log in"), "Claude", true, null))
        assertEquals("You have control. Claude waits.", browserLine(v.copy(control = "you"), "Claude", true, null))
        assertEquals("Reconnecting… This picture is from 10:02:11", browserLine(v, "Claude", false, "10:02:11"))
    }
}
