package org.altbeacon.beacon.service.scanner

import android.os.Build
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ScanStartLimiterTest {

    private var originalSdkInt = 0

    @Before
    fun setUp() {
        originalSdkInt = Build.VERSION.SDK_INT
        ScanStartLimiter.reset()
    }

    @After
    fun tearDown() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdkInt)
        ScanStartLimiter.reset()
    }

    @Test
    fun allowsFiveStartsInThirtySeconds() {
        for (i in 0 until 4) {
            ScanStartLimiter.recordStart(10_000L + i * 1000L)
        }

        assertEquals(0L, ScanStartLimiter.getDelayMillis(14_000L))
    }

    @Test
    fun delaysTheSixthStartUntilTheFirstLeavesTheWindow() {
        for (i in 0 until 5) {
            ScanStartLimiter.recordStart(10_000L + i * 1000L)
        }

        // The first start at 10 s leaves the 30 s window at 40 s, with a second of margin
        assertEquals(26_000L, ScanStartLimiter.getDelayMillis(15_000L))
        assertEquals(0L, ScanStartLimiter.getDelayMillis(41_000L))
    }

    @Test
    fun countsOnlyTheLatestFiveStarts() {
        for (i in 0 until 8) {
            ScanStartLimiter.recordStart(10_000L + i * 1000L)
        }

        // The fifth latest start is the one at 13 s
        assertEquals(1_000L, ScanStartLimiter.getDelayMillis(43_000L))
    }

    @Test
    fun tellsTheDelayOfAStartLater() {
        for (i in 0 until 5) {
            ScanStartLimiter.recordStart(10_000L + i * 1000L)
        }

        assertEquals(11_000L, ScanStartLimiter.getDelayMillis(30_000L))
    }

    @Test
    fun neverDelaysBeforeAndroidN() {
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 23)
        for (i in 0 until 5) {
            ScanStartLimiter.recordStart(10_000L + i * 1000L)
        }

        assertEquals(0L, ScanStartLimiter.getDelayMillis(15_000L))
    }
}
