package com.limelight.profiles;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.limelight.TestLogSuppressor;
import com.limelight.preferences.SharedPreferencesDataStore;

import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Edits made through the overlaying SharedPreferences while a profile is active must
 * take effect immediately, persist with that profile, and also reach the base prefs.
 */
@Config(sdk = {33}, shadows = {com.limelight.shadows.ShadowMoonBridge.class, com.limelight.shadows.ShadowGameManager.class})
@RunWith(RobolectricTestRunner.class)
public class OverlayEditorTest {
    private Context ctx;

    @BeforeClass
    public static void suppressInvalidIdLogs() {
        TestLogSuppressor.install();
    }

    @Before
    public void setup() {
        ctx = ApplicationProvider.getApplicationContext();
        ProfilesManager.instance = null;
    }

    private SettingsProfile activateProfile(String json) {
        ProfilesManager pm = ProfilesManager.getInstance();
        pm.load(ctx);
        Type type = new TypeToken<Map<String, Object>>(){}.getType();
        Map<String, Object> opts = new Gson().fromJson(json, type);
        SettingsProfile profile = new SettingsProfile(UUID.randomUUID(), "OverlayEditorTest", 0, 0, opts);
        pm.add(profile);
        pm.setActive(profile.getUuid());
        return profile;
    }

    @Test
    public void editIntWhileProfileActiveUpdatesProfileAndBase() {
        SettingsProfile profile = activateProfile("{\"video_bitrate_kbps\":15000}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
        assertEquals(15000, overlay.getInt("video_bitrate_kbps", -1));

        assertTrue(overlay.edit().putInt("video_bitrate_kbps", 24000).commit());

        // The value read through the same overlay is the new one, not masked by the stale profile value.
        assertEquals(24000, overlay.getInt("video_bitrate_kbps", -1));
        // Written into the active profile's options map...
        assertEquals(24000, ((Number) profile.getOptions().get("video_bitrate_kbps")).intValue());
        // ...and mirrored into the base preferences.
        assertEquals(24000, PreferenceManager.getDefaultSharedPreferences(ctx).getInt("video_bitrate_kbps", -1));
        // Deactivating the profile still shows the edited value.
        pm.setActive(null);
        assertEquals(24000, pm.getOverlayingSharedPreferences(ctx).getInt("video_bitrate_kbps", -1));
    }

    @Test
    public void editWhileProfileActiveSurvivesProfileReload() {
        UUID id = activateProfile("{\"video_bitrate_kbps\":15000,\"checkbox_enable_rumble\":false}").getUuid();
        ProfilesManager pm = ProfilesManager.getInstance();
        pm.getOverlayingSharedPreferences(ctx).edit()
                .putInt("video_bitrate_kbps", 30000)
                .putBoolean("checkbox_enable_rumble", true)
                .putLong("decoder_flush_delay_ms", 42L)
                .putFloat("number_zoom_scale", 1.25f)
                .putString("test_overlay_string", "edited")
                .apply();

        ProfilesManager.instance = null;
        ProfilesManager reloaded = ProfilesManager.getInstance();
        assertTrue(reloaded.load(ctx));
        SettingsProfile reloadedProfile = reloaded.getActive();
        assertNotNull(reloadedProfile);
        assertEquals(id, reloadedProfile.getUuid());

        SharedPreferences overlay = reloaded.getOverlayingSharedPreferences(ctx);
        assertEquals(30000, overlay.getInt("video_bitrate_kbps", -1));
        assertTrue(overlay.getBoolean("checkbox_enable_rumble", false));
        assertEquals(42L, overlay.getLong("decoder_flush_delay_ms", -1L));
        assertEquals(1.25f, overlay.getFloat("number_zoom_scale", -1f), 0.0001f);
        assertEquals("edited", overlay.getString("test_overlay_string", null));
    }

    @Test
    public void editRemoveAndStringSetWhileProfileActive() {
        activateProfile("{\"checkbox_enable_rumble\":true}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
        assertTrue(overlay.getBoolean("checkbox_enable_rumble", false));

        Set<String> hiddenApps = new LinkedHashSet<>(Arrays.asList("com.example.one", "com.example.two"));
        assertTrue(overlay.edit()
                .putStringSet("hidden_apps", hiddenApps)
                .putBoolean("checkbox_enable_rumble", false)
                .commit());

        assertEquals(hiddenApps, overlay.getStringSet("hidden_apps", null));
        assertFalse(overlay.getBoolean("checkbox_enable_rumble", true));

        // A JSON round trip turns a Set into a List; the overlay must still answer with a Set.
        ProfilesManager.instance = null;
        ProfilesManager reloaded = ProfilesManager.getInstance();
        reloaded.load(ctx);
        SharedPreferences overlayAfterReload = reloaded.getOverlayingSharedPreferences(ctx);
        assertEquals(hiddenApps, overlayAfterReload.getStringSet("hidden_apps", null));
        assertFalse(overlayAfterReload.getBoolean("checkbox_enable_rumble", true));

        // remove() drops the key from the profile and from the base preferences.
        assertTrue(overlayAfterReload.edit().remove("hidden_apps").commit());
        assertNull(overlayAfterReload.getStringSet("hidden_apps", null));
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx).contains("hidden_apps"));
    }

    @Test
    public void noActiveProfileUsesBasePreferencesDirectly() {
        ProfilesManager pm = ProfilesManager.getInstance();
        pm.load(ctx);
        SharedPreferences base = PreferenceManager.getDefaultSharedPreferences(ctx);
        assertSame(base, pm.getOverlayingSharedPreferences(ctx));

        // SharedPreferencesDataStore used by the settings fragment delegates every type.
        SharedPreferencesDataStore dataStore = new SharedPreferencesDataStore(pm.getOverlayingSharedPreferences(ctx));
        dataStore.putString("test_string_key", "value");
        dataStore.putBoolean("test_bool_key", true);
        dataStore.putInt("test_int_key", 7);
        dataStore.putLong("test_long_key", 8L);
        dataStore.putFloat("test_float_key", 2.5f);
        assertEquals("value", dataStore.getString("test_string_key", null));
        assertTrue(dataStore.getBoolean("test_bool_key", false));
        assertEquals(7, dataStore.getInt("test_int_key", 0));
        assertEquals(8L, dataStore.getLong("test_long_key", 0L));
        assertEquals(2.5f, dataStore.getFloat("test_float_key", 0f), 0.0001f);
    }

    @Test
    public void settingsDataStoreWritesThroughActiveProfile() {
        SettingsProfile profile = activateProfile("{\"checkbox_enable_rumble\":true}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferencesDataStore dataStore = new SharedPreferencesDataStore(pm.getOverlayingSharedPreferences(ctx));
        assertTrue(dataStore.getBoolean("checkbox_enable_rumble", false));

        dataStore.putBoolean("checkbox_enable_rumble", false);

        assertFalse(dataStore.getBoolean("checkbox_enable_rumble", true));
        // The active profile now carries the edited value...
        assertEquals(Boolean.FALSE, profile.getOptions().get("checkbox_enable_rumble"));
        // ...and the base store was updated as well.
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean("checkbox_enable_rumble", true));
        // The effective configuration reads the edited value too.
        assertFalse(com.limelight.preferences.PreferenceConfiguration.readPreferences(ctx).enableRumble);
    }

    @Test
    public void unappliedEditorDoesNotChangeReadsProfileOrNotify() {
        SettingsProfile profile = activateProfile("{\"video_bitrate_kbps\":15000}");
        ProfilesManager pm = ProfilesManager.getInstance();
        final int[] notifications = {0};
        ProfilesManager.ProfileChangeListener listener = () -> notifications[0]++;
        pm.addListener(listener);
        try {
            SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
            SharedPreferences.Editor editor = overlay.edit()
                    .putInt("video_bitrate_kbps", 24000)
                    .putBoolean("checkbox_enable_rumble", true);

            // While the editor is still being built, reads and the profile's options are untouched.
            assertEquals(15000, overlay.getInt("video_bitrate_kbps", -1));
            assertEquals(15000, ((Number) profile.getOptions().get("video_bitrate_kbps")).intValue());
            assertFalse(overlay.contains("checkbox_enable_rumble"));
            assertEquals(0, notifications[0]);

            editor.apply();
            assertEquals(24000, overlay.getInt("video_bitrate_kbps", -1));
            assertTrue(overlay.getBoolean("checkbox_enable_rumble", false));
            assertEquals(1, notifications[0]);
        } finally {
            pm.removeListener(listener);
        }
    }

    @Test
    public void noOpApplyDoesNotNotifyAgain() {
        activateProfile("{\"checkbox_enable_rumble\":false}");
        ProfilesManager pm = ProfilesManager.getInstance();
        final int[] notifications = {0};
        ProfilesManager.ProfileChangeListener listener = () -> notifications[0]++;
        pm.addListener(listener);
        try {
            SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
            overlay.edit().putBoolean("checkbox_enable_rumble", true).apply();
            assertEquals(1, notifications[0]);

            // Applying the identical value again changes nothing, so no save or notification.
            overlay.edit().putBoolean("checkbox_enable_rumble", true).apply();
            assertEquals(1, notifications[0]);

            // Removing a key the profile does not define leaves its options unchanged as well.
            overlay.edit().remove("definitely_not_a_profile_key").apply();
            assertEquals(1, notifications[0]);
        } finally {
            pm.removeListener(listener);
        }
    }

    @Test
    public void readPreferencesDoesNotSeedDefaultsIntoActiveProfile() {
        SettingsProfile profile = activateProfile("{\"video_bitrate_kbps\":15000}");
        Set<String> before = new LinkedHashSet<>(profile.getOptions().keySet());

        // Reading configuration seeds defaults and runs legacy migrations on the base store only.
        com.limelight.preferences.PreferenceConfiguration.readPreferences(ctx);
        com.limelight.preferences.PreferenceConfiguration.readPreferences(ctx);

        assertEquals(before, new LinkedHashSet<>(profile.getOptions().keySet()));
        assertEquals(15000, ((Number) profile.getOptions().get("video_bitrate_kbps")).intValue());
        // The read-side defaults did reach the base preferences.
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx).getAll().isEmpty());
    }

    @Test
    public void cachedOverlaySeesReplacedOptionsMap() {
        SettingsProfile profile = activateProfile("{\"video_bitrate_kbps\":15000}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
        // Hot paths (audio packets, input callbacks) get the same wrapper back.
        assertSame(overlay, pm.getOverlayingSharedPreferences(ctx));

        // EditProfileActivity.saveProfile() replaces the map on the same profile object.
        Map<String, Object> replacement = new java.util.LinkedHashMap<>();
        replacement.put("video_bitrate_kbps", 22000);
        profile.setOptions(replacement);
        assertEquals(22000, overlay.getInt("video_bitrate_kbps", -1));
    }

    @Test
    public void getStringSetReturnsACopy() {
        activateProfile("{}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
        assertTrue(overlay.edit()
                .putStringSet("hidden_apps", new LinkedHashSet<>(Arrays.asList("a", "b")))
                .commit());

        Set<String> first = overlay.getStringSet("hidden_apps", null);
        first.add("injected");
        assertEquals(new LinkedHashSet<>(Arrays.asList("a", "b")), overlay.getStringSet("hidden_apps", null));
    }

    @Test
    public void clearOnOverlayClearsBaseAndBaseOverridesButKeepsProfileOnlyOptions() {
        SettingsProfile profile = activateProfile(
                "{\"video_bitrate_kbps\":15000,\"profile_only_option\":\"keep-me\"}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferences base = PreferenceManager.getDefaultSharedPreferences(ctx);
        base.edit()
                .putInt("video_bitrate_kbps", 10000)
                .putBoolean("checkbox_enable_rumble", true)
                .putString("base_only_option", "v")
                .apply();
        SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);
        assertEquals(15000, overlay.getInt("video_bitrate_kbps", -1));

        assertTrue(overlay.edit().clear().commit());

        // The base store is cleared like a regular SharedPreferences.Editor.clear().
        assertTrue(base.getAll().isEmpty());
        // Overrides of keys that were in the base store are dropped: they must not resurrect
        // values that were just cleared from base.
        assertFalse(profile.getOptions().containsKey("video_bitrate_kbps"));
        assertFalse(overlay.contains("video_bitrate_kbps"));
        assertFalse(overlay.contains("checkbox_enable_rumble"));
        assertNull(overlay.getString("base_only_option", null));
        // Options that only ever existed in the profile are not part of the base store and survive.
        assertTrue(profile.getOptions().containsKey("profile_only_option"));
        assertEquals("keep-me", overlay.getString("profile_only_option", null));
    }

    @Test
    public void clearThenPutInSameEditorKeepsThePut() {
        SettingsProfile profile = activateProfile("{\"video_bitrate_kbps\":15000}");
        ProfilesManager pm = ProfilesManager.getInstance();
        SharedPreferences base = PreferenceManager.getDefaultSharedPreferences(ctx);
        base.edit().putInt("video_bitrate_kbps", 10000).apply();
        SharedPreferences overlay = pm.getOverlayingSharedPreferences(ctx);

        assertTrue(overlay.edit().clear().putInt("video_bitrate_kbps", 21000).commit());

        assertEquals(21000, overlay.getInt("video_bitrate_kbps", -1));
        assertEquals(21000, base.getInt("video_bitrate_kbps", -1));
        assertEquals(21000, ((Number) profile.getOptions().get("video_bitrate_kbps")).intValue());
    }

    @Test
    public void legacyKeyLeftInProfileDoesNotRerunBaseMigration() {
        // Profiles created before v31 can carry old keys in their options map. The migration
        // owns the base store only: a legacy key in a profile must neither be used to rewrite
        // base values nor retrigger on every read.
        SettingsProfile profile = activateProfile(
                "{\"checkbox_51_surround\":true,\"checkbox_disable_frame_drop\":true,\"checkbox_stretch_video\":true}");
        SharedPreferences base = PreferenceManager.getDefaultSharedPreferences(ctx);
        base.edit().putString("frame_pacing", "smoothness").putString("list_audio_config", "2").apply();

        com.limelight.preferences.PreferenceConfiguration.readPreferences(ctx);
        com.limelight.preferences.PreferenceConfiguration.readPreferences(ctx);

        assertEquals("smoothness", base.getString("frame_pacing", null));
        assertEquals("2", base.getString("list_audio_config", null));
        // Profile-owned legacy keys are left untouched (they are not silently deleted).
        assertTrue(profile.getOptions().containsKey("checkbox_51_surround"));
        assertTrue(profile.getOptions().containsKey("checkbox_disable_frame_drop"));
        assertTrue(profile.getOptions().containsKey("checkbox_stretch_video"));
    }

    @Test
    public void legacyKeyInBaseStillMigratesOnce() {
        activateProfile("{}");
        SharedPreferences base = PreferenceManager.getDefaultSharedPreferences(ctx);
        base.edit()
                .putBoolean("checkbox_disable_frame_drop", true)
                .putBoolean("checkbox_stretch_video", true)
                .putBoolean("checkbox_51_surround", true)
                .apply();

        com.limelight.preferences.PreferenceConfiguration.readPreferences(ctx);

        assertEquals("balanced", base.getString("frame_pacing", null));
        assertEquals("stretch", base.getString("list_video_scale_mode", null));
        assertEquals("51", base.getString("list_audio_config", null));
        assertFalse(base.contains("checkbox_disable_frame_drop"));
        assertFalse(base.contains("checkbox_stretch_video"));
        assertFalse(base.contains("checkbox_51_surround"));
    }
}
