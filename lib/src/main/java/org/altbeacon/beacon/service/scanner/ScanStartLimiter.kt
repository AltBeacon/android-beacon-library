package org.altbeacon.beacon.service.scanner

import android.os.Build
import android.os.SystemClock
import androidx.annotation.VisibleForTesting

/**
 * Keeps the library's Bluetooth scan starts under Android's limit.
 *
 * Since Android 7.0 the Bluetooth stack refuses a scan start when the app already started 5 scans
 * in the last 30 seconds.  It only logs "App '...' is scanning too frequently": the app gets no
 * error, and the scan delivers nothing until it is started again.  The library starts a scan for
 * each scan cycle, for a change to or from background mode, before the scan timeout, and each time
 * the app starts ranging or monitoring after stopping them all.  A scan job also starts a
 * background scan each time it stops scanning, so with scan jobs each switch to the background and
 * back takes two starts.  A few quick switches between foreground and background reach the limit.
 * Every scan the library starts is counted here: the scan cycles, the background scans, the
 * Bluetooth Medic scan test and the backup scan of the intent scan strategy.  A scan cycle start
 * over the limit waits until Android allows it.
 *
 * The count is kept for the process: Android's limit is per app, so scans started by another
 * process of the app are not counted.
 */
object ScanStartLimiter {
    /** Scan starts Android allows in [WINDOW_MILLIS]. */
    const val MAX_STARTS = 5

    /** The window of Android's limit. */
    const val WINDOW_MILLIS = 30000L

    // Covers the time from the start here to the stack's own count of it
    private const val MARGIN_MILLIS = 1000L

    // The latest starts, oldest first (elapsedRealtime)
    private val starts = ArrayDeque<Long>()

    /**
     * Counts a scan start, now.
     */
    @JvmStatic
    @Synchronized
    fun recordStart() {
        recordStart(SystemClock.elapsedRealtime())
    }

    @Synchronized
    internal fun recordStart(now: Long) {
        starts.addLast(now)
        while (starts.size > MAX_STARTS) {
            starts.removeFirst()
        }
    }

    /**
     * @return how long a scan start at [time] (elapsedRealtime) has to wait for Android to allow
     * it, or 0 if Android allows it then
     */
    @JvmStatic
    @Synchronized
    fun getDelayMillis(time: Long): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || starts.size < MAX_STARTS) {
            return 0
        }
        return (starts.first() + WINDOW_MILLIS + MARGIN_MILLIS - time).coerceAtLeast(0)
    }

    /**
     * @return how long a scan start now has to wait for Android to allow it, or 0 if it can start now
     */
    @JvmStatic
    fun getDelayMillis(): Long = getDelayMillis(SystemClock.elapsedRealtime())

    @VisibleForTesting
    @JvmStatic
    @Synchronized
    fun reset() {
        starts.clear()
    }
}
