package com.rubleuskia.foreignlanguagelearner.catalog

import android.app.Application
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/** R5-AND1-01: a download stopped a few seconds after the screen was off; now a foreground service keeps the app running. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en")
class DownloadServiceTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun oneServiceCoversAllDownloadsUnderWay() {
        val shadow = shadowOf(application)
        val downloads = ForegroundDownloads(application)
        downloads.begin()
        downloads.begin()
        assertEquals(DownloadService::class.java.name, shadow.nextStartedService.component?.className)
        assertNull(shadow.nextStartedService)
        downloads.end()
        assertNull("The other book is still on its way", shadow.nextStoppedService)
        downloads.end()
        assertEquals(DownloadService::class.java.name, shadow.nextStoppedService.component?.className)
        downloads.begin()
        assertEquals(DownloadService::class.java.name, shadow.nextStartedService.component?.className)
    }

    @Test
    fun theServiceIsInTheForegroundAndKeepsTheProcessorAwakeUntilItStops() {
        val controller = Robolectric.buildService(DownloadService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        val notification = shadowOf(service).lastForegroundNotification
        assertEquals("Downloading book…", shadowOf(notification).contentTitle)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service.foregroundServiceType)
        val lock: PowerManager.WakeLock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(lock.isHeld)
        controller.destroy()
        assertFalse(lock.isHeld)
    }
}
