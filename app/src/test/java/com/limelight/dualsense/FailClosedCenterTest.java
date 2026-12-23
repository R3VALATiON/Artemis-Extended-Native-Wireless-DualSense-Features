package com.limelight.dualsense;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;

@Config(sdk = 33)
@RunWith(RobolectricTestRunner.class)
public class FailClosedCenterTest {
    private Context context;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences("dualsense_fail_closed_diagnostics", Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    @Test public void repeatedFailuresEnableSmallExportableDump() {
        for (int i = 0; i < 2; i++) {
            FailClosedCenter.recordFailure(context, "microphone",
                    "DualSense microphone capture", "route not verified");
        }
        assertFalse(FailClosedCenter.hasRepeatedFailures(context));
        FailClosedCenter.recordFailure(context, "microphone",
                "DualSense microphone capture", "route not verified");
        assertTrue(FailClosedCenter.hasRepeatedFailures(context));
        assertEquals(3, FailClosedCenter.failures(context).get(0).count);

        String dump = FailClosedCenter.buildDiagnosticDump(context);
        assertTrue(dump.contains("DualSense microphone capture"));
        assertTrue(dump.contains("route not verified"));
        assertTrue(dump.getBytes(StandardCharsets.UTF_8).length <= FailClosedCenter.MAX_DUMP_BYTES);
    }

    @Test public void successClearsRecordedFailure() {
        FailClosedCenter.recordFailure(context, "microphone", "Microphone", "permission denied");
        assertEquals(1, FailClosedCenter.failures(context).size());
        FailClosedCenter.recordSuccess(context, "microphone");
        assertTrue(FailClosedCenter.failures(context).isEmpty());
    }
}
