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
 *
 * Android 17's Bluetooth stack (the Pixel 9's ScanThrottler) gives each app 6 minutes of scan
 * allowance an hour, and charges none while the app is on screen.  Off screen, low latency uses
 * it at 100% of real time and low power at 10%.  Once it is used up, every scan of the app gets
 * 512 ms of every 10.24 s until the allowance refills, an hour after the last refill.  A batch
 * scan (report delay > 0) gets neither the screen-off downgrade nor the scan timeout, so a low
 * power batch scan keeps 140 ms of every 1.4 s off screen, and the allowance pays for it all
 * hour.  The stack raises a report delay under 5 s to 5 s, so the results are fetched every
 * second instead (flushPendingScanResults).
 * The allowance is in Google's Bluetooth module, which Pixels have.  Samsung phones with
 * Android 17 have no allowance, so by default only phones with Google's module get the batch
 * scan (Settings.android17BatchScanMode).
 */
@RequiresApi(Build.VERSION_CODES.LOLLIPOP)
class Android17ThrottledScanManager(private val context: Context) {
    companion object {
        private const val TAG = "Android17ThrottledScanManager"
        private const val ANDROID_17 = 37
        private const val GOOGLE_BLUETOOTH_PACKAGE = "com.google.android.bluetooth"
        const val BATCH_REPORT_DELAY_MILLIS = 5000L
        const val BATCH_FLUSH_INTERVAL_MILLIS = 1000L
        // Low power leaves at most about 1.5 s between results.  The screen-off mode, 512 ms of every
        // 10.24 s, leaves about 10 s, and about 20 s when a beacon misses one of those listens (up to
        // 19.2 s on a Pixel 9), so a longer gap means that two listens in a row got nothing
        private const val BATCH_GAP_MILLIS = 25000L
        private const val MIN_BATCH_GAP_RESTART_INTERVAL_MILLIS = 60000L
        // Results less than this apart come from the same listen (the screen-off mode listens 512 ms)
        private const val BATCH_LISTEN_MILLIS = 600L
        // Low power listens every 1.4 s and the screen-off mode every 10.24 s, so results from two
        // listens less than this apart show that the chip is not at the screen-off rate
        private const val SCREEN_OFF_LISTEN_GAP_MILLIS = 9000L
        // How many gaps of 9 to 25 s in a row, with no shorter one between them, show the screen-off rate
        private const val SCREEN_OFF_GAPS_BEFORE_RESTART = 4
        // While the screen-off rate stays after a restart, the wait for the next one doubles up to this
        private const val MAX_SCREEN_OFF_RESTART_INTERVAL_MILLIS = 16 * 60000L
    }

    private val beaconManager: BeaconManager = BeaconManager.getInstanceForApplication(context)

    // Whether the running scan is a batch scan, set on the scan thread
    @Volatile
    private var mBatchScanStarted = false

    // When the latest batch scan result was heard, and when a gap last restarted the scan
    // (elapsedRealtime), on the main thread
    private var mLastBatchResultTime = 0L
    private var mLastBatchGapRestartTime = 0L
    // Gaps in a row at the screen-off rate, and the wait before the next restart for them, on the
    // main thread
    private var mScreenOffGapCount = 0
    private var mScreenOffRestartIntervalMillis = MIN_BATCH_GAP_RESTART_INTERVAL_MILLIS
    // Whether the phone has Google's Bluetooth module, null until checked
    private var mHasGoogleBluetoothStack: Boolean? = null

    fun isBatchScanStarted(): Boolean = mBatchScanStarted

    fun setBatchScanStarted(started: Boolean) {
        mBatchScanStarted = started
    }

    /**
     * A batch scan is about to start: its gaps count from its own first result.
     */
    @MainThread
    fun resetGapTracking() {
        mLastBatchResultTime = 0L
        mScreenOffGapCount = 0
    }

    /**
     * Whether to scan with a low power batch scan for Android 17's scan allowance: on Android 17
     * and later, in a foreground service that scans all the time, while the app is not on screen.
     * On screen, scanning costs no allowance, so the scan stays in low latency.
     */
    fun isAndroid17BatchScanNeeded(backgroundFlag: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < ANDROID_17 || !backgroundFlag) {
            return false
        }
        val settings = beaconManager.activeSettings
        // Apps turn on the foreground service with Settings.ForegroundServiceScanStrategy, or with
        // BeaconManager.enableForegroundServiceScanning, which leaves the scan strategy in the
        // settings as it was.  Both work with or without a notification.
        if (settings.scanStrategy !is Settings.ForegroundServiceScanStrategy &&
            !beaconManager.isForegroundServiceScanningEnabled
        ) {
            return false
        }
        val mode = settings.android17BatchScanMode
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

    // Whether the phone has Google's Bluetooth module, which has the scan allowance.  The library's
    // manifest makes the package visible (<queries>).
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

    /**
     * Whether the batch scan has to start again, given its latest results.
     *
     * When a batch scan is stopped and started again within a few ms, the Bluetooth stack can
     * restart the chip's batch scan twice, and the chip refuses the second set of parameters
     * (COMMAND_DISALLOWED, seen on a Pixel 9).  The stack does so itself when Android 17's scan
     * allowance runs out and refills at once.  The stack then charges low power while the chip
     * goes on with 512 ms of every 10.24 s, or delivers nothing, until the scan starts again.
     * Gaps of 10 and 20 s are also normal while the stack holds the scan in its screen-off mode
     * after the allowance runs out, and starting the scan again then can make the chip refuse the
     * parameters itself (a Pixel 9 delivered nothing after such a restart).
     * So the scan starts again, at most once a minute:
     * - after a gap longer than two of those listens: the chip delivers nothing;
     * - after SCREEN_OFF_GAPS_BEFORE_RESTART gaps of about 10 or 20 s in a row: the chip runs at
     *   the screen-off rate.  The app can't tell the chip bug from the stack's own screen-off mode,
     *   so while that rate stays after a restart, the wait before the next one doubles, up to
     *   MAX_SCREEN_OFF_RESTART_INTERVAL_MILLIS.  Results from listens less than 9 s apart show the
     *   chip is back at the low power rate, and reset the wait.
     */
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
                // A result from a later listen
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
