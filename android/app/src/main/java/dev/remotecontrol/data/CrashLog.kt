package dev.remotecontrol.data

import android.content.Context
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Remembers why the app crashed, so the cause can be read in Settings on the next launch
 * (the phone is usually far from a computer with adb). Newest report first, capped at [MAX_CHARS].
 */
object CrashLog {
    const val FILE = "crash.txt"
    const val MAX_CHARS = 16_384
    private const val FRAMES = 25

    @Volatile private var dir: File? = null
    /** The current report, for Settings; null when there is none. */
    val latest = MutableStateFlow<String?>(null)
    /** Called for errors caught by [handler] (not real crashes) so the UI can say something went wrong. */
    @Volatile var onCaught: ((Throwable) -> Unit)? = null

    /** Catches failures in background coroutines: record them instead of letting Android kill the app. */
    val handler = CoroutineExceptionHandler { _, t ->
        record(t, "background task (recovered)")
        runCatching { onCaught?.invoke(t) }
    }

    /** Record uncaught exceptions on any thread, then let Android's normal crash handling run. */
    fun install(ctx: Context) {
        val d = ctx.filesDir
        dir = d
        latest.value = read(d)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, t ->
            record(t, "crash on thread ${thread.name}")
            previous?.uncaughtException(thread, t)
        }
    }

    fun record(t: Throwable, where: String) {
        val d = dir ?: return
        runCatching { write(d, format(t, where, System.currentTimeMillis())); latest.value = read(d) }
    }

    fun clear() { dir?.let { clear(it) }; latest.value = null }

    /**
     * Run one unit of work (one frame, one notification) inside a long-lived collector: a failure is recorded and the
     * collector carries on, instead of dying and leaving the app frozen. Cancellation still stops it.
     */
    inline fun guard(where: String, block: () -> Unit) {
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { record(e, where) }
    }

    fun format(t: Throwable, where: String, nowMs: Long): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(nowMs))
        val sb = StringBuilder("$time · $where\n")
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 4) {
            sb.append(if (depth == 0) "" else "Caused by: ").append(cur.javaClass.name).append(": ").append(cur.message ?: "").append('\n')
            cur.stackTrace.take(FRAMES).forEach { sb.append("  at ").append(it).append('\n') }
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        return sb.toString()
    }

    fun write(dir: File, report: String) {
        val f = File(dir, FILE)
        val old = if (f.exists()) f.readText() else ""
        f.writeText((report + "\n" + old).take(MAX_CHARS))
    }

    fun read(dir: File): String? = File(dir, FILE).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }

    fun clear(dir: File) { File(dir, FILE).delete() }
}
