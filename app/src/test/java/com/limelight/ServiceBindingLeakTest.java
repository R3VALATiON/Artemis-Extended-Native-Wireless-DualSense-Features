package com.limelight;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;

import androidx.test.core.app.ApplicationProvider;

import com.limelight.computers.ComputerManagerService;
import com.limelight.preferences.GlPreferences;

import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * NEW-C3: an Activity must unbind a ComputerManagerService binding even when
 * it is destroyed before onServiceConnected() delivered the binder, and a
 * ServiceConnection callback that arrives after destruction must be ignored.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33}, shadows = {com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class})
public class ServiceBindingLeakTest {
    private Context context;
    private ShadowApplication shadowApp;

    @BeforeClass
    public static void suppressInvalidIdLogs() {
        TestLogSuppressor.install();
    }

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        shadowApp = Shadows.shadowOf((Application) context);
    }

    /** PcView defers completeOnCreate() to a GL callback; pre-seed the cached
     *  GL renderer so create() binds synchronously like it does on a warm start. */
    private void useCachedGlRenderer() {
        GlPreferences glPrefs = GlPreferences.readPreferences(context);
        glPrefs.glRenderer = "robolectric";
        glPrefs.savedFingerprint = Build.FINGERPRINT;
        assertTrue(glPrefs.writePreferences());
    }

    private static Object field(Activity activity, String name) throws Exception {
        Field f = activity.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(activity);
    }

    @Test
    public void pcViewUnbindsWhenDestroyedBeforeServiceConnects() throws Exception {
        useCachedGlRenderer();

        ActivityController<PcView> controller = Robolectric.buildActivity(PcView.class).create();
        assertEquals("PcView should have requested the ComputerManagerService binding",
                1, shadowApp.getBoundServiceConnections().size());
        assertEquals(0, shadowApp.getUnboundServiceConnections().size());

        // onServiceConnected() was never delivered (binder not ready) when the
        // Activity goes away. The binding must still be released.
        controller.destroy();

        assertEquals(1, shadowApp.getUnboundServiceConnections().size());
        assertNull(field(controller.get(), "managerBinder"));
    }

    @Test
    public void appViewUnbindsWhenDestroyedBeforeServiceConnects() throws Exception {
        Intent intent = new Intent(context, AppView.class);
        intent.putExtra(AppView.UUID_EXTRA, "00000000-0000-0000-0000-000000000000");
        intent.putExtra(AppView.NAME_EXTRA, "Test PC");

        ActivityController<AppView> controller = Robolectric.buildActivity(AppView.class, intent).create();
        assertEquals("AppView should have requested the ComputerManagerService binding",
                1, shadowApp.getBoundServiceConnections().size());
        assertEquals(0, shadowApp.getUnboundServiceConnections().size());

        controller.destroy();

        assertEquals(1, shadowApp.getUnboundServiceConnections().size());
        assertNull(field(controller.get(), "managerBinder"));
    }

    @Test
    public void lateServiceConnectionAfterDestroyIsIgnored() throws Exception {
        useCachedGlRenderer();

        ActivityController<PcView> controller = Robolectric.buildActivity(PcView.class).create();
        ServiceConnection connection = shadowApp.getBoundServiceConnections().get(0);

        controller.destroy();
        assertEquals(1, shadowApp.getUnboundServiceConnections().size());

        ComputerManagerService.ComputerManagerBinder binder =
                mock(ComputerManagerService.ComputerManagerBinder.class);
        // Simulate the system delivering the binder after onDestroy().
        connection.onServiceConnected(new ComponentName(context, ComputerManagerService.class), binder);
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        verifyNoInteractions(binder);
        assertNull(field(controller.get(), "managerBinder"));
        assertEquals("A late callback must not unbind a second time",
                1, shadowApp.getUnboundServiceConnections().size());
    }
}
