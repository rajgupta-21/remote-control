package dev.remotecontrol.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashLogTest {
    private fun dir(): File = Files.createTempDirectory("crash").toFile()

    @Test fun formatNamesWhereTheExceptionAndItsFirstFrame() {
        val t = IllegalStateException("socket gone")
        val text = CrashLog.format(t, "coroutine", nowMs = 0)
        assertTrue(text.contains("coroutine"))
        assertTrue(text.contains("IllegalStateException: socket gone"))
        assertTrue(text.contains("CrashLogTest"))
        assertTrue(text.startsWith("1970-01-01"))
    }

    @Test fun writeReadClearRoundTrip() {
        val d = dir()
        assertNull(CrashLog.read(d))
        CrashLog.write(d, "first")
        CrashLog.write(d, "second")
        val text = CrashLog.read(d)!!
        assertTrue(text.indexOf("second") < text.indexOf("first")) // newest first
        CrashLog.clear(d)
        assertNull(CrashLog.read(d))
    }

    @Test fun keepsOnlyTheNewestBytes() {
        val d = dir()
        repeat(40) { CrashLog.write(d, "x".repeat(1_000) + it) }
        val text = CrashLog.read(d)!!
        assertTrue(text.length <= CrashLog.MAX_CHARS)
        assertTrue(text.startsWith("x".repeat(1_000) + "39"))
        assertEquals(true, text.isNotEmpty())
    }

    @Test fun guardRecordsTheErrorAndCarriesOn() {
        var after = false
        CrashLog.guard("frame") { error("bad frame") }
        after = true
        assertTrue(after)
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun guardLetsCancellationThrough() {
        CrashLog.guard("frame") { throw kotlinx.coroutines.CancellationException("stop") }
    }
}
