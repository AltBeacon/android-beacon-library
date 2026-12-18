package org.altbeacon.beacon.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;

import org.altbeacon.beacon.BeaconParser;
import org.altbeacon.beacon.service.scanner.ScanStartLimiter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.Set;

@Config(sdk = 28)
@RunWith(RobolectricTestRunner.class)
public class ScanHelperTest {
    private final Set<BeaconParser> beaconParsers = Collections.singleton(
            new BeaconParser().setBeaconLayout("m:2-3=0215,i:4-19,i:20-21,i:22-23,p:24-24"));
    private Context context;

    @Before
    public void setUp() {
        ScanStartLimiter.reset();
        context = RuntimeEnvironment.getApplication();
        BluetoothAdapter adapter = ((BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE)).getAdapter();
        shadowOf(adapter).setEnabled(true);
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON);
    }

    @After
    public void tearDown() {
        ScanStartLimiter.reset();
    }

    @Test
    public void backgroundScanStartsCountAgainstAndroidsLimit() {
        ScanHelper scanHelper = new ScanHelper(context);

        for (int i = 0; i < ScanStartLimiter.MAX_STARTS - 1; i++) {
            scanHelper.startAndroidOBackgroundScan(beaconParsers);
        }
        assertEquals("A start under the limit waits", 0, ScanStartLimiter.getDelayMillis());

        scanHelper.startAndroidOBackgroundScan(beaconParsers);
        assertTrue("The start after the limit must wait", ScanStartLimiter.getDelayMillis() > 0);
    }
}
