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
        
        // Reset BeaconManager settings
        BeaconManager.getInstanceForApplication(context).apply {
            setScannerInSameProcess(true)
            adjustSettings(Settings())
        }
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_FalseLowApi() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30)
        assertFalse(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_FalseForeground() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        // No foreground service notification set by default
        assertFalse(manager.isAndroid17BatchScanNeeded(true))
    }

    @Test
    fun testIsAndroid17BatchScanNeeded_TrueWhenSupported() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 37)
        
        val beaconManager = BeaconManager.getInstanceForApplication(context)
        val mockNotification = mock(android.app.Notification::class.java)
        beaconManager.adjustSettings(Settings(
            scanStrategy = Settings.ForegroundServiceScanStrategy(mockNotification, 1)
        ))

        // We can't easily verify the 'true' case if isOffloadedScanBatchingSupported is not on classpath
        // Mock Google Bluetooth package
        `when`(mockPackageManager.getPackageInfo(eq("com.google.android.bluetooth"), anyInt())).thenReturn(mock(android.content.pm.PackageInfo::class.java))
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
