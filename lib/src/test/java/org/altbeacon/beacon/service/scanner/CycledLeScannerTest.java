package org.altbeacon.beacon.service.scanner;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.os.SystemClock;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;

@Config(sdk = 28)
@RunWith(RobolectricTestRunner.class)
public class CycledLeScannerTest {

    private static final long FIVE_MINUTES_MILLIS = 5 * 60 * 1000l;
    private static final long FOREGROUND_SCAN_PERIOD_MILLIS = 1100l;

    private static final long BACKGROUND_BETWEEN_SCAN_PERIOD_MILLIS = 10000l;

    private Context context;
    private CycledLeScanner scanner;

    private final CycledLeScanCallback callback = new CycledLeScanCallback() {
        @Override
        public void onLeScan(BluetoothDevice device, int rssi, byte[] scanRecord, long timestampMs) {
        }

        @Override
        public void onCycleEnd() {
        }
    };

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        scanner = CycledLeScanner.createScanner(context, FOREGROUND_SCAN_PERIOD_MILLIS, 0, false, null, null);
        ScanStartLimiter.reset();
    }

    @After
    public void tearDown() {
        ScanStartLimiter.reset();
    }

    @Test
    public void maxScanDurationIsUnderFiveMinuteOsScanTimeout() {
        assertTrue(CycledLeScanner.ANDROID_N_MAX_SCAN_DURATION_MILLIS < FIVE_MINUTES_MILLIS);
    }

    @Test
    public void stopsScanBeforeFiveMinutesWhenLongScanForcingEnabled() throws Exception {
        scanner.setLongScanForcingEnabled(true);
        markScanStarted();

        ShadowSystemClock.advanceBy(Duration.ofMillis(FIVE_MINUTES_MILLIS - 2 * FOREGROUND_SCAN_PERIOD_MILLIS));

        assertTrue(mustStopScan());
    }

    @Test
    public void keepsScanningEarlyInTheScan() throws Exception {
        scanner.setLongScanForcingEnabled(true);
        markScanStarted();

        ShadowSystemClock.advanceBy(Duration.ofMinutes(1));

        assertFalse(mustStopScan());
    }

    @Test
    public void doesNotStopScanWhenLongScanForcingDisabled() throws Exception {
        markScanStarted();

        ShadowSystemClock.advanceBy(Duration.ofMillis(FIVE_MINUTES_MILLIS - 2 * FOREGROUND_SCAN_PERIOD_MILLIS));

        assertFalse(mustStopScan());
    }

    @Test
    public void keepsTheScanOnBetweenCyclesWhenAndroidWouldRefuseTheNextStart() throws Exception {
        CycledLeScanner scanner = scanningInBackground();
        for (int i = 0; i < ScanStartLimiter.MAX_STARTS; i++) {
            ScanStartLimiter.recordStart();
        }

        finishScanCycle(scanner);

        assertTrue(getBoolean(scanner, "mScanningLeftOn"));
    }

    @Test
    public void stopsTheScanBetweenCyclesUnderTheStartLimit() throws Exception {
        CycledLeScanner scanner = scanningInBackground();

        finishScanCycle(scanner);

        assertFalse(getBoolean(scanner, "mScanningLeftOn"));
    }

    @Test
    public void doesNotRestartTheScanForBackgroundModeWhenTheScanStaysTheSame() throws Exception {
        scanner.setScanPeriods(FOREGROUND_SCAN_PERIOD_MILLIS, BACKGROUND_BETWEEN_SCAN_PERIOD_MILLIS, true);
        assertFalse(getBoolean(scanner, "mRestartNeeded"));

        scanner.setScanPeriods(FOREGROUND_SCAN_PERIOD_MILLIS, 0, false);
        assertFalse(getBoolean(scanner, "mRestartNeeded"));
    }

    @Test
    public void restartsTheScanForBackgroundModeByDefault() throws Exception {
        CycledLeScanner scanner = new CycledLeScannerForJellyBeanMr2(context, FOREGROUND_SCAN_PERIOD_MILLIS, 0, false, callback, null);

        scanner.setScanPeriods(FOREGROUND_SCAN_PERIOD_MILLIS, BACKGROUND_BETWEEN_SCAN_PERIOD_MILLIS, true);

        assertTrue(getBoolean(scanner, "mRestartNeeded"));
    }

    // A scanner in its scan period, which pauses between scans in background mode
    private CycledLeScanner scanningInBackground() throws Exception {
        CycledLeScanner scanner = CycledLeScanner.createScanner(context, FOREGROUND_SCAN_PERIOD_MILLIS,
                BACKGROUND_BETWEEN_SCAN_PERIOD_MILLIS, true, callback, null);
        Field field = CycledLeScanner.class.getDeclaredField("mScanning");
        field.setAccessible(true);
        field.setBoolean(scanner, true);
        return scanner;
    }

    private void finishScanCycle(CycledLeScanner scanner) throws Exception {
        Method method = CycledLeScanner.class.getDeclaredMethod("finishScanCycle");
        method.setAccessible(true);
        method.invoke(scanner);
    }

    private boolean getBoolean(CycledLeScanner scanner, String name) throws Exception {
        Field field = CycledLeScanner.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(scanner);
    }

    private void markScanStarted() throws Exception {
        Field field = CycledLeScanner.class.getDeclaredField("mCurrentScanStartTime");
        field.setAccessible(true);
        field.setLong(scanner, SystemClock.elapsedRealtime());
    }

    private boolean mustStopScan() throws Exception {
        Method method = CycledLeScanner.class.getDeclaredMethod("mustStopScanToPreventAndroidNScanTimeout");
        method.setAccessible(true);
        return (Boolean) method.invoke(scanner);
    }
}
