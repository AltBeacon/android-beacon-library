package org.altbeacon.beacon.service.scanner

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import org.altbeacon.beacon.BeaconManager
import org.altbeacon.beacon.Settings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class Android17ThrottledScanManagerTest {

    private lateinit var context: Context
    private lateinit var manager: Android17ThrottledScanManager
    private lateinit var mockPackageManager: PackageManager
    private lateinit var mockBluetoothAdapter: BluetoothAdapter
    private var originalSdkInt = 0

    @Before
    fun setUp() {
        context = spy(RuntimeEnvironment.getApplication())
        mockPackageManager = mock(PackageManager::class.java)
        `when`(context.packageManager).thenReturn(mockPackageManager)

        val bluetoothManager = mock(BluetoothManager::class.java)
        mockBluetoothAdapter = mock(BluetoothAdapter::class.java)
        `when`(context.getSystemService("bluetooth")).thenReturn(bluetoothManager)
        `when`(bluetoothManager.adapter).thenReturn(mockBluetoothAdapter)

        manager = Android17ThrottledScanManager(context)
        originalSdkInt = Build.VERSION.SDK_INT

        // Reset BeaconManager settings
        BeaconManager.getInstanceForApplication(context).apply {
            setScannerInSameProcess(true)
            adjustSettings(Settings())
        }
    }

    // BeaconManager is a singleton, so a foreground service a test turns on would stay on for the next
    @After
    fun tearDown() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdkInt)
        BeaconManager.getInstanceForApplication(context).apply {
            revertSettings()
            disableForegroundServiceScanning()
        }
    }

    // The tests compile against the BluetoothAdapter of the android-test jar (Android 4.1), which has
    // no batch scan API, and run on Robolectric's, which has it, so the call is stubbed by reflection
    private fun stubBatchScanSupported() {
        val method = BluetoothAdapter::class.java.getMethod("isOffloadedScanBatchingSupported")
        `when`(method.invoke(mockBluetoothAdapter)).thenReturn(true)
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_FalseLowApi() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30)
        assertFalse(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_FalseForeground() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        // No foreground service by default
        assertFalse(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_TrueWhenSupported() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)

        val beaconManager = BeaconManager.getInstanceForApplication(context)
        val mockNotification = mock(android.app.Notification::class.java)
        beaconManager.adjustSettings(Settings(
            scanStrategy = Settings.ForegroundServiceScanStrategy(mockNotification, 1),
            // ON skips the check for Google's Bluetooth module, whose API 33 call this SDK level lacks
            android17BatchScanMode = Settings.Android17BatchScanMode.ON
        ))
        stubBatchScanSupported()

        assertTrue(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_FalseOnScreen() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        BeaconManager.getInstanceForApplication(context).adjustSettings(Settings(
            scanStrategy = Settings.ForegroundServiceScanStrategy(mock(android.app.Notification::class.java), 1),
            android17BatchScanMode = Settings.Android17BatchScanMode.ON
        ))
        stubBatchScanSupported()

        assertFalse(manager.isAndroid17BatchScanNeeded(false))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_TrueWithScanStrategyAndNoNotification() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        val beaconManager = BeaconManager.getInstanceForApplication(context)
        beaconManager.adjustSettings(Settings(
            scanStrategy = Settings.ForegroundServiceScanStrategy(Settings.ForegroundServiceScanStrategy.NotificationSource.NEW, 1),
            android17BatchScanMode = Settings.Android17BatchScanMode.ON
        ))
        stubBatchScanSupported()

        assertTrue(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_TrueWithEnableForegroundServiceScanning() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        val beaconManager = BeaconManager.getInstanceForApplication(context)
        beaconManager.adjustSettings(Settings(android17BatchScanMode = Settings.Android17BatchScanMode.ON))
        // The older API leaves the scan strategy in the settings as it was
        beaconManager.enableForegroundServiceScanning(mock(android.app.Notification::class.java), 1)
        assertFalse(beaconManager.activeSettings.scanStrategy is Settings.ForegroundServiceScanStrategy)
        stubBatchScanSupported()

        assertTrue(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_TrueWithEnableForegroundServiceScanningAndNoNotification() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        val beaconManager = BeaconManager.getInstanceForApplication(context)
        beaconManager.adjustSettings(Settings(android17BatchScanMode = Settings.Android17BatchScanMode.ON))
        beaconManager.enableForegroundServiceScanning(null, 1)
        stubBatchScanSupported()

        assertTrue(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testResetGapTracking_NewBatchScanDoesNotCountTheGapBeforeIt() {
        manager.setBatchScanStarted(true)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        val result1 = mock(ScanResult::class.java)
        `when`(result1.timestampNanos).thenReturn(1000L * 1000000L)
        manager.restartBatchScanAfterGap(listOf(result1), true)

        // A new batch scan whose first result comes 39 s after the old scan's last one
        manager.resetGapTracking()
        val result2 = mock(ScanResult::class.java)
        `when`(result2.timestampNanos).thenReturn(40000L * 1000000L)

        assertFalse(manager.restartBatchScanAfterGap(listOf(result2), true))
    }

    @Test
    fun testBatchScanState() {
        assertFalse(manager.isBatchScanStarted())
        manager.setBatchScanStarted(true)
        assertTrue(manager.isBatchScanStarted())
        manager.setBatchScanStarted(false)
        assertFalse(manager.isBatchScanStarted())
    }

    @Test
    fun testRestartBatchScanAfterGap_NoGap() {
        manager.setBatchScanStarted(true)
        val result = mock(ScanResult::class.java)
        `when`(result.timestampNanos).thenReturn(1000L * 1000000L)
        
        val results = listOf(result)
        assertFalse(manager.restartBatchScanAfterGap(results, true))
    }

    @Test
    fun testRestartBatchScanAfterGap_WithLargeGap() {
        manager.setBatchScanStarted(true)
        
        // Advance clock so sinceLastRestart is initially large
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))

        // First result
        val result1 = mock(ScanResult::class.java)
        `when`(result1.timestampNanos).thenReturn(1000L * 1000000L)
        manager.restartBatchScanAfterGap(listOf(result1), true)
        
        // Second result with a 30s gap
        val result2 = mock(ScanResult::class.java)
        `when`(result2.timestampNanos).thenReturn(31000L * 1000000L)
        
        assertTrue(manager.restartBatchScanAfterGap(listOf(result2), true))
    }

    @Test
    fun testRestartBatchScanAfterGap_ScreenOffGaps() {
        manager.setBatchScanStarted(true)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))

        // Gaps between 9s and 25s increment screenOffGapCount
        // BATCH_LISTEN_MILLIS = 600
        // SCREEN_OFF_LISTEN_GAP_MILLIS = 9000
        // BATCH_GAP_MILLIS = 25000
        // SCREEN_OFF_GAPS_BEFORE_RESTART = 4

        var lastTimeNanos = 1000L * 1000000L // Start at 1s
        for (i in 0..4) {
            val result = mock(ScanResult::class.java)
            // 10s gap each time (10000ms)
            `when`(result.timestampNanos).thenReturn(lastTimeNanos)
            val restarted = manager.restartBatchScanAfterGap(listOf(result), true)
            if (i < 4) {
                assertFalse("Should not restart before 4 gaps, failed at $i", restarted)
            } else {
                assertTrue("Should restart at 4 gaps", restarted)
            }
            lastTimeNanos += 10000L * 1000000L
        }
    }
}
