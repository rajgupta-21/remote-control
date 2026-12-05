package dev.remotecontrol.service

import dev.remotecontrol.model.NetSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewNoticeTest {
    private fun e(status: Int, error: String? = null) = NetSummary("r1", "POST", "/api/cart", status, error = error)

    @Test fun serverErrorNotifies() =
        assertEquals("Preview :3000 — POST /api/cart returned 500", previewErrorNotice(e(500), 3000, lastAt = null, now = 1_000))

    @Test fun failedRequestNotifies() =
        assertEquals("Preview :3000 — POST /api/cart failed: ECONNRESET", previewErrorNotice(e(0, "ECONNRESET"), 3000, null, 1_000))

    @Test fun successAndClientErrorsDoNot() {
        assertNull(previewErrorNotice(e(200), 3000, null, 1_000))
        assertNull(previewErrorNotice(e(404), 3000, null, 1_000))
    }

    @Test fun rateLimitedTo30sPerPreview() {
        assertNull(previewErrorNotice(e(500), 3000, lastAt = 1_000, now = 30_999))
        assertEquals("Preview :3000 — POST /api/cart returned 500", previewErrorNotice(e(500), 3000, lastAt = 1_000, now = 31_000))
    }
}
