package org.altbeacon.beacon.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.job.JobParameters;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.os.Looper;

import org.altbeacon.beacon.Region;
import org.altbeacon.beacon.service.scanner.CycledLeScanner;
import org.altbeacon.beacon.service.scanner.ScanStartLimiter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

@Config(sdk = 28)
@RunWith(RobolectricTestRunner.class)
public class ScanJobTest {
    private static final int IMMEDIATE_SCAN_JOB_ID = 1;
    private static final int PERIODIC_SCAN_JOB_ID = 2;

    @Before
    public void setUp() {
        ScanStartLimiter.reset();
        Context context = RuntimeEnvironment.getApplication();
        BluetoothAdapter adapter = ((BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE)).getAdapter();
        shadowOf(adapter).setEnabled(true);
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON);
        ScanJob.setOverrideImmediateScanJobId(IMMEDIATE_SCAN_JOB_ID);
        ScanJob.setOverridePeriodicScanJobId(PERIODIC_SCAN_JOB_ID);

        // What the scan job restores: one ranged region, scanned in the foreground with no pause
        ScanState scanState = new ScanState(context);
        scanState.setMonitoringStatus(MonitoringStatus.getInstanceForApplication(context));
        scanState.setBackgroundMode(false);
        scanState.setForegroundScanPeriod(1100L);
        scanState.setForegroundBetweenScanPeriod(0L);
        scanState.setBackgroundScanPeriod(10000L);
        scanState.setBackgroundBetweenScanPeriod(300000L);
        Map<Region, RangeState> rangedRegions = new HashMap<>();
        rangedRegions.put(new Region("all beacons", null, null, null), new RangeState(new Callback(context.getPackageName())));
        scanState.setRangedRegionState(rangedRegions);
        scanState.save();
    }

    @After
    public void tearDown() {
        ScanJob.setOverrideImmediateScanJobId(-1);
        ScanJob.setOverridePeriodicScanJobId(-1);
        ScanStartLimiter.reset();
    }

    @Test
    public void aJobStartedAgainWhileItScans_stopsTheScanOfTheScannerItReplaces() throws Exception {
        ScanJob scanJob = Robolectric.buildService(ScanJob.class).create().get();
        JobParameters jobParameters = mock(JobParameters.class);
        when(jobParameters.getJobId()).thenReturn(IMMEDIATE_SCAN_JOB_ID);

        scanJob.onStartJob(jobParameters);
        CycledLeScanner first = awaitScanning(scanJob, null);
        // Android starts the job again on the same instance, without stopping it first
        scanJob.onStartJob(jobParameters);
        CycledLeScanner second = awaitScanning(scanJob, first);

        assertFalse("The replaced scanner must stop scanning", isScanningEnabled(first));
        assertTrue(isScanningEnabled(second));

        scanJob.onStopJob(jobParameters);
        assertFalse(isScanningEnabled(second));
    }

    // onStartJob scans on a thread of its own: waits until it scans with a scanner other than the given one
    private CycledLeScanner awaitScanning(ScanJob scanJob, CycledLeScanner other) throws Exception {
        Field scanHelperField = ScanJob.class.getDeclaredField("mScanHelper");
        scanHelperField.setAccessible(true);
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle();
            ScanHelper scanHelper = (ScanHelper) scanHelperField.get(scanJob);
            CycledLeScanner scanner = scanHelper == null ? null : scanHelper.getCycledScanner();
            if (scanner != null && scanner != other && isScanningEnabled(scanner)) {
                return scanner;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("The scan job did not start scanning");
    }

    private static boolean isScanningEnabled(CycledLeScanner scanner) throws Exception {
        Field scanningEnabled = CycledLeScanner.class.getDeclaredField("mScanningEnabled");
        scanningEnabled.setAccessible(true);
        return scanningEnabled.getBoolean(scanner);
    }
}
