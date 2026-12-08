package dev.remotecontrol.service

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.constants.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class LiveServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun reset() { LiveService.resetForTest() }

    /** The crash: stopService() before the service called startForeground() → ForegroundServiceDidNotStartInTimeException. */
    @Test fun stoppingRightAfterStartingNeverCallsStopService() {
        LiveService.update(app, 2)
        LiveService.update(app, 0)
        assertNull("stopService would break the foreground promise", shadowOf(app).nextStoppedService)
        val first = shadowOf(app).nextStartedService
        val second = shadowOf(app).nextStartedService
        assertEquals(2, first.getIntExtra("count", -1))
        assertEquals(0, second.getIntExtra("count", -1))
    }

    @Test fun nothingRunningMeansNothingToStop() {
        LiveService.update(app, 0)
        assertNull(shadowOf(app).nextStartedService)
        assertNull(shadowOf(app).nextStoppedService)
    }

    @Test fun aStopRequestStillKeepsTheForegroundPromiseThenStops() {
        val i = Intent(app, LiveService::class.java).putExtra("count", 0)
        val service = Robolectric.buildService(LiveService::class.java, i).create().startCommand(0, 1).get()
        // Robolectric drops the notification object when it's removed on stop, but keeps the id startForeground() set
        assertEquals("startForeground must be called before stopping", Constants.NOTIFY_ID_LIVE, shadowOf(service).lastForegroundNotificationId)
        assertTrue(shadowOf(service).isForegroundStopped)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }
}
