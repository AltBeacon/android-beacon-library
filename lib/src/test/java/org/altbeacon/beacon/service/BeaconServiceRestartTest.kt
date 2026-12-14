package org.altbeacon.beacon.service

import android.app.Notification
import android.app.Service
import android.content.Intent
import org.altbeacon.beacon.BeaconManager
import org.altbeacon.beacon.Region
import org.altbeacon.beacon.logging.LogManager
import org.altbeacon.beacon.logging.Loggers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Android starts a sticky service again with a null intent after it stopped the app's process, e.g.
 * when the user revoked a permission, and shows its last foreground service notification again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BeaconServiceRestartTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var service: ServiceController<BeaconService>
    private var isForegroundServiceScanningEnabled = false

    @Before
    fun before() {
        ShadowLog.stream = System.err
        LogManager.setLogger(Loggers.verboseLogger())
        LogManager.setVerboseLoggingEnabled(true)
        BeaconManager.setsManifestCheckingDisabled(true)
        MonitoringStatus.getInstanceForApplication(context).clear()
        service = Robolectric.buildService(BeaconService::class.java).create()
    }

    @After
    fun after() {
        service.destroy()
        MonitoringStatus.getInstanceForApplication(context).clear()
        if (isForegroundServiceScanningEnabled) {
            BeaconManager.getInstanceForApplication(context).disableForegroundServiceScanning()
        }
    }

    @Test
    fun aServiceStartedAgainByAndroidWithNothingToScanForStops() {
        val result = service.get().onStartCommand(null, 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun aServiceStartedByTheAppKeepsRunning() {
        val result = service.get().onStartCommand(Intent(context, BeaconService::class.java), 0, 1)

        assertEquals(Service.START_STICKY, result)
        assertFalse(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun aServiceWithABoundClientKeepsRunningWhenStartedAgainByAndroid() {
        service.bind()

        service.get().onStartCommand(null, 0, 1)

        assertFalse(shadowOf(service.get()).isStoppedBySelf)
    }

    @Test
    fun aServiceThatMonitorsARegionKeepsRunningWhenStartedAgainByAndroid() {
        service.get().startMonitoringBeaconsInRegion(Region("region", null, null, null), Callback(context.packageName))

        service.get().onStartCommand(null, 0, 1)

        assertFalse(shadowOf(service.get()).isStoppedBySelf)
    }

    // An app that starts scanning in Application.onCreate starts the service right after Android's restart
    @Test
    fun aServiceStartedByTheAppRightAfterARestartStaysInTheForeground() {
        service.destroy()
        enableForegroundServiceScanning()
        service = Robolectric.buildService(BeaconService::class.java).create()
        service.get().onStartCommand(null, 0, 1)

        service.get().onStartCommand(Intent(context, BeaconService::class.java), 0, 2)

        assertFalse(shadowOf(service.get()).isForegroundStopped)
        assertEquals(NOTIFICATION_ID, shadowOf(service.get()).lastForegroundNotificationId)
    }

    @Suppress("DEPRECATION") // the unit tests compile against the Android 4.1 stubs of android-test 4.1.1.4
    private fun enableForegroundServiceScanning() {
        val notification = Notification.Builder(context)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        BeaconManager.getInstanceForApplication(context).enableForegroundServiceScanning(notification, NOTIFICATION_ID)
        isForegroundServiceScanningEnabled = true
    }

    private companion object {
        const val NOTIFICATION_ID = 456
    }
}
