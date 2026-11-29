package org.altbeacon.beacon.service.scanner

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import org.altbeacon.beacon.BeaconManager
import org.altbeacon.beacon.Settings
import org.altbeacon.beacon.logging.LogManager

/**
 * Manages the Android 17 scan allowance and batch scanning.
 */
@RequiresApi(Build.VERSION_CODES.LOLLIPOP)
class Android17ThrottledScanManager(private val context: Context) {
    companion object {
        private const val TAG = "Android17ThrottledScanManager"
        private const val ANDROID_17 = 37
        private const val GOOGLE_BLUETOOTH_PACKAGE = "com.google.android.bluetooth"
        const val BATCH_REPORT_DELAY_MILLIS = 5000L
        const val BATCH_FLUSH_INTERVAL_MILLIS = 1000L
        private const val BATCH_GAP_MILLIS = 25000L
        private const val MIN_BATCH_GAP_RESTART_INTERVAL_MILLIS = 60000L
        private const val BATCH_LISTEN_MILLIS = 600L
        private const val SCREEN_OFF_LISTEN_GAP_MILLIS = 9000L
        private const val SCREEN_OFF_GAPS_BEFORE_RESTART = 4
        private const val MAX_SCREEN_OFF_RESTART_INTERVAL_MILLIS = 16 * 60000L
    }

    private val beaconManager: BeaconManager = BeaconManager.getInstanceForApplication(context)

    @Volatile
    private var mBatchScanStarted = false

    private var mLastBatchResultTime = 0L
    private var mLastBatchGapRestartTime = 0L
    private var mScreenOffGapCount = 0
    private var mScreenOffRestartIntervalMillis = MIN_BATCH_GAP_RESTART_INTERVAL_MILLIS
    private var mHasGoogleBluetoothStack: Boolean? = null

    fun isBatchScanStarted(): Boolean = mBatchScanStarted

    fun setBatchScanStarted(started: Boolean) {
        mBatchScanStarted = started
        if (started) {
            mLastBatchResultTime = 0L
            mScreenOffGapCount = 0
        }
    }

    fun isAndroid17BatchScanNeeded(backgroundFlag: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < ANDROID_17 || !backgroundFlag ||
            beaconManager.foregroundServiceNotification == null
        ) {
            return false
        }
        val mode = beaconManager.activeSettings.android17BatchScanMode
        if (mode == Settings.Android17BatchScanMode.OFF ||
            (mode == Settings.Android17BatchScanMode.AUTO && !hasGoogleBluetoothStack())
        ) {
            return false
        }
        try {
            val bluetoothAdapter = getBluetoothAdapter()
            if (bluetoothAdapter != null && bluetoothAdapter.isOffloadedScanBatchingSupported) {
                return true
            }
            LogManager.w(TAG, "This Bluetooth chip has no batch scan, so the scan stays in low latency")
        } catch (e: SecurityException) {
            LogManager.w(TAG, "SecurityException checking for batch scan support", e)
        }
        return false
    }

    private fun hasGoogleBluetoothStack(): Boolean {
        if (mHasGoogleBluetoothStack == null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        GOOGLE_BLUETOOTH_PACKAGE,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(GOOGLE_BLUETOOTH_PACKAGE, 0)
                }
                mHasGoogleBluetoothStack = true
            } catch (e: PackageManager.NameNotFoundException) {
                mHasGoogleBluetoothStack = false
            }
            LogManager.d(TAG, "Google's Bluetooth module: %s", if (mHasGoogleBluetoothStack == true) "yes" else "no")
        }
        return mHasGoogleBluetoothStack!!
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        return bluetoothManager.adapter
    }

    @MainThread
    fun restartBatchScanAfterGap(results: List<ScanResult>, scanActive: Boolean): Boolean {
        val heardTimes = LongArray(results.size)
        for (i in results.indices) {
            heardTimes[i] = results[i].timestampNanos / 1000000
        }
        heardTimes.sort()
        var longestGap = 0L
        for (heardTime in heardTimes) {
            val gap = if (mLastBatchResultTime > 0) heardTime - mLastBatchResultTime else 0L
            if (gap > BATCH_LISTEN_MILLIS) {
                if (gap < SCREEN_OFF_LISTEN_GAP_MILLIS) {
                    mScreenOffGapCount = 0
                    mScreenOffRestartIntervalMillis = MIN_BATCH_GAP_RESTART_INTERVAL_MILLIS
                } else if (gap <= BATCH_GAP_MILLIS) {
                    mScreenOffGapCount++
                }
                longestGap = Math.max(longestGap, gap)
            }
            mLastBatchResultTime = Math.max(mLastBatchResultTime, heardTime)
        }
        if (!mBatchScanStarted || !scanActive) {
            return false
        }
        val now = SystemClock.elapsedRealtime()
        val sinceLastRestart = now - mLastBatchGapRestartTime
        if (longestGap > BATCH_GAP_MILLIS && sinceLastRestart >= MIN_BATCH_GAP_RESTART_INTERVAL_MILLIS) {
            LogManager.d(TAG, "Restarting the batch scan after a gap of %s ms", longestGap)
        } else if (mScreenOffGapCount >= SCREEN_OFF_GAPS_BEFORE_RESTART &&
            sinceLastRestart >= mScreenOffRestartIntervalMillis
        ) {
            LogManager.d(
                TAG, "Restarting the batch scan after %s gaps in a row at the screen-off rate, " +
                        "next time no sooner than %s ms after this", mScreenOffGapCount,
                Math.min(mScreenOffRestartIntervalMillis * 2, MAX_SCREEN_OFF_RESTART_INTERVAL_MILLIS)
            )
            mScreenOffRestartIntervalMillis = Math.min(
                mScreenOffRestartIntervalMillis * 2,
                MAX_SCREEN_OFF_RESTART_INTERVAL_MILLIS
            )
        } else {
            return false
        }
        mLastBatchGapRestartTime = now
        return true
    }
}
