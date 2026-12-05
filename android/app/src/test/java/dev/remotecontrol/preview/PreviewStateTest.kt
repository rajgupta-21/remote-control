package dev.remotecontrol.preview

import dev.remotecontrol.model.NetRecord
import dev.remotecontrol.model.NetSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewStateTest {
    @Test fun ringsKeepTheNewest() {
        val s = PreviewState()
        repeat(510) { s.addNet("p1", NetSummary("$it", "GET", "/$it", 200)) }
        repeat(1005) { s.addConsole("p1", ConsoleEntry("log", "m$it")) }
        assertEquals(500, s.net("p1").size); assertEquals("10", s.net("p1").first().id)
        assertEquals(1000, s.console("p1").size); assertEquals("m5", s.console("p1").first().text)
    }

    @Test fun parsesConsoleAndInspectMessagesFromThePage() {
        val c = parseBridge("""{"type":"console","level":"error","args":["Boom",{"a":1}],"stack":"Error: Boom\n  at x (app.js:3:1)","source":"http://x/app.js","line":3}""") as BridgeMsg.Console
        assertEquals("error", c.entry.level); assertEquals("Boom {\"a\":1}", c.entry.text); assertEquals(3, c.entry.line)
        val i = parseBridge("""{"type":"inspect","selector":"main > button.buy","w":120,"h":40,"html":"<button class=\"buy\">Buy</button>","styles":{"color":"red"}}""") as BridgeMsg.Inspect
        assertEquals("main > button.buy", i.result.selector); assertEquals("red", i.result.styles["color"])
        assertNull(parseBridge("not json"))
    }

    @Test fun askFormatters() {
        assertEquals("The preview logged an error:\n```\nBoom\nError: Boom\n  at x\n```\n", askConsole(ConsoleEntry("error", "Boom", stack = "Error: Boom\n  at x")))
        val r = NetRecord("1", "POST", "/api/cart", 500, reqBody = "{\"q\":1}", resBody = "{\"error\":\"nope\"}")
        assertEquals("This request in the preview returned 500:\n```\nPOST /api/cart → 500\nrequest: {\"q\":1}\nresponse: {\"error\":\"nope\"}\n```\n", askNetwork(r))
        assertEquals("About this element in the preview (main > button.buy):\n```html\n<button>Buy</button>\n```\n", askElement(InspectResult("main > button.buy", 1, 1, "<button>Buy</button>")))
    }
}
