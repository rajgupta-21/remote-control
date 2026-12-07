package dev.remotecontrol.design

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewportTest {
    private val page = """<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>t</title></head><body></body></html>"""

    @Test fun fixedWidthReplacesTheViewportMeta() {
        assertEquals(page.replace("content=\"width=device-width, initial-scale=1\"", "content=\"width=1280\""), withViewport(page, 1280))
    }

    @Test fun fitKeepsThePageAsItIs() {
        assertEquals(page, withViewport(page, 0))
    }

    @Test fun pageWithoutAViewportGetsOneAtTheStartOfHead() {
        assertEquals("<html><head><meta name=\"viewport\" content=\"width=768\"><title>t</title></head></html>", withViewport("<html><head><title>t</title></head></html>", 768))
    }

    @Test fun singleQuotesAndAttributeOrderAreHandled() {
        assertEquals("<head><meta content=\"width=390\" name='viewport'></head>", withViewport("<head><meta content='width=device-width' name='viewport'></head>", 390))
    }
}
