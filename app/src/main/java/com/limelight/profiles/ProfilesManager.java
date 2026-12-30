package com.limelight.profiles;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.limelight.LimeLog;
import com.limelight.preferences.PreferenceConfiguration;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class ProfilesManager {
    private static final String PROFILES_DIR = "profiles";
    private static final String PROFILES_FILE = "profiles.json";

    static ProfilesManager instance;

    private final Map<UUID, SettingsProfile> profiles = new LinkedHashMap<>();
    private UUID activeProfileId;
    private final List<ProfileChangeListener> listeners = new ArrayList<>();
    private Context appContext; // Application context for auto-save
    private OverlaySharedPreferences cachedOverlay;

    private ProfilesManager() {}

    public static synchronized ProfilesManager getInstance() {
        if (instance == null) {
            instance = new ProfilesManager();
        }
        return instance;
    }

    public synchronized boolean load(Context context) {
        LimeLog.info("ArtemisProfile: Loading profile...");
        if (context == null) {
            return false;
        }

        try {
            this.appContext = context.getApplicationContext();
        } catch (Exception e) {
            // If getApplicationContext() fails (e.g., during app startup), use the context directly
            this.appContext = context;
        }

        // Additional safety check
        if (this.appContext == null) {
            return false;
        }

        try {
            File dir = new File(this.appContext.getFilesDir(), PROFILES_DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                return false;
            }
            File file = new File(dir, PROFILES_FILE);
            if (!file.exists()) {
                // We don't want to warn user about profile not exist
                return true;
            }
            try (Reader reader = new FileReader(file)) {
                Gson gson = new Gson();
                Type type = new TypeToken<ProfilesData>(){}.getType();
                ProfilesData data = gson.fromJson(reader, type);
                if (data != null && data.profiles != null) {
                    profiles.clear();
                    for (SettingsProfile p : data.profiles) {
                        profiles.put(p.getUuid(), p);
                    }
                    activeProfileId = data.activeProfileId;
                }
            } catch (IOException e) {
                LimeLog.warning("ArtemisProfile: Failed to load profiles from file:" + e);
                e.printStackTrace();
                return false;
            }
        } catch (Exception e) {
            LimeLog.warning("ArtemisProfile: Failed to load profiles:" + e);
            e.printStackTrace();
            return false;
        }

        return true;
    }

    public synchronized boolean save(Context context) {
        if (context == null) {
            return false;
        }

        try {
            File dir = new File(context.getFilesDir(), PROFILES_DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                return false;
            }
            File file = new File(dir, PROFILES_FILE);
            try (Writer writer = new FileWriter(file)) {
                Gson gson = new Gson();
                ProfilesData data = new ProfilesData();
                data.profiles = new ArrayList<>(profiles.values());
                data.activeProfileId = activeProfileId;
                gson.toJson(data, writer);
            } catch (IOException e) {
                LimeLog.warning("ArtemisProfile: Failed to save profiles to file:" + e);
                e.printStackTrace();
                return false;
            }
        } catch (Exception e) {
            LimeLog.warning("ArtemisProfile: Failed to save profiles:" + e);
            e.printStackTrace();
            return false;
        }

        return true;
    }

    public synchronized List<SettingsProfile> getProfiles() {
        return new ArrayList<>(profiles.values());
    }

    public synchronized void add(SettingsProfile profile) {
        profiles.put(profile.getUuid(), profile);
        notifyListeners();
        saveIfPossible();
    }

    public synchronized void update(SettingsProfile profile) {
        profiles.put(profile.getUuid(), profile);
        notifyListeners();
        saveIfPossible();
    }

    public synchronized void delete(UUID uuid) {
        profiles.remove(uuid);
        if (uuid.equals(activeProfileId)) {
            activeProfileId = null;
        }
        notifyListeners();
        saveIfPossible();
    }

    public synchronized void setActive(UUID uuid) {
        activeProfileId = uuid;
        notifyListeners();
        saveIfPossible();
    }

    public synchronized SettingsProfile getActive() {
        return activeProfileId == null ? null : profiles.get(activeProfileId);
    }

    @NonNull
    public synchronized String getActiveName() {
        SettingsProfile active = getActive();
        return active == null ? "" : active.getName();
    }

    public synchronized void addListener(ProfileChangeListener listener) {
        listeners.add(listener);
    }

    public synchronized void removeListener(ProfileChangeListener listener) {
        listeners.remove(listener);
    }

    private synchronized void notifyListeners() {
        for (ProfileChangeListener listener : listeners) {
            listener.onProfilesChanged();
        }
    }

    private static class ProfilesData {
        List<SettingsProfile> profiles;
        UUID activeProfileId;
    }

    public interface ProfileChangeListener {
        void onProfilesChanged();
    }

    /**
     * Returns a SharedPreferences that overlays the active profile's options on top of the real prefs.
     *
     * <p>Reads are answered by the active profile when it defines the key. Edits are applied to
     * both the active profile's options and the base preferences: a setting changed while a
     * profile is active takes effect immediately (no longer masked by the overlay), is persisted
     * with that profile, and is mirrored into the base preferences so it is not lost when the
     * profile is deactivated.</p>
     *
     * <p>The same wrapper is reused while the same profile stays active, because audio and input
     * callbacks read preferences on every packet/frame. It resolves the profile's current options
     * map on each access, so replacing the map via {@code setOptions()} is still observed.</p>
     */
    public synchronized SharedPreferences getOverlayingSharedPreferences(Context context) {
        SharedPreferences base = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context);
        SettingsProfile active = getActive();
        if (active == null || active.getOptions() == null) {
            return base;
        }
        if (cachedOverlay == null || cachedOverlay.profile != active || cachedOverlay.base != base) {
            cachedOverlay = new OverlaySharedPreferences(base, active);
        }
        return cachedOverlay;
    }

    /**
     * Wraps a SharedPreferences to override and shadow values from a profile's options map.
     */
    private class OverlaySharedPreferences implements SharedPreferences {
        private final SharedPreferences base;
        private final SettingsProfile profile;

        OverlaySharedPreferences(SharedPreferences base, SettingsProfile profile) {
            this.base = base;
            this.profile = profile;
        }

        /** Current options of the profile; setOptions() replaces this map on the same profile object. */
        private Map<String, Object> patch() {
            return profile.getOptions();
        }

        @Override public Map<String, ?> getAll() {
            synchronized (ProfilesManager.this) {
                Map<String, Object> combined = new LinkedHashMap<>(base.getAll());
                Map<String, Object> patch = patch();
                if (patch != null) {
                    combined.putAll(patch);
                }
                return combined;
            }
        }
        @Override public String getString(String key, String defValue) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                if (patch != null && patch.containsKey(key)) {
                    Object value = patch.get(key);
                    return value instanceof String ? (String) value : defValue;
                }
                return base.getString(key, defValue);
            }
        }
        @Override public int getInt(String key, int defValue) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                if (patch != null && patch.containsKey(key)) {
                    Object value = patch.get(key);
                    return value instanceof Number ? ((Number) value).intValue() : defValue;
                }
                return base.getInt(key, defValue);
            }
        }
        @Override public long getLong(String key, long defValue) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                if (patch != null && patch.containsKey(key)) {
                    Object value = patch.get(key);
                    return value instanceof Number ? ((Number) value).longValue() : defValue;
                }
                return base.getLong(key, defValue);
            }
        }
        @Override public float getFloat(String key, float defValue) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                if (patch != null && patch.containsKey(key)) {
                    Object value = patch.get(key);
                    return value instanceof Number ? ((Number) value).floatValue() : defValue;
                }
                return base.getFloat(key, defValue);
            }
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                if (patch != null && patch.containsKey(key)) {
                    Object value = patch.get(key);
                    return value instanceof Boolean ? (Boolean) value : defValue;
                }
                return base.getBoolean(key, defValue);
            }
        }
        @Override public Set<String> getStringSet(String key, Set<String> defValues) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                if (patch != null && patch.containsKey(key)) {
                    Object value = patch.get(key);
                    if (value instanceof Collection) {
                        // Profiles round-trip through JSON, which turns string sets into arrays.
                        // Also return a copy so callers can never mutate the stored options map.
                        Set<String> restored = new LinkedHashSet<>();
                        for (Object item : (Collection<?>) value) {
                            if (item instanceof String) {
                                restored.add((String) item);
                            }
                        }
                        return restored;
                    }
                    return defValues;
                }
                Set<String> baseValue = base.getStringSet(key, defValues);
                return baseValue == null ? null : new LinkedHashSet<>(baseValue);
            }
        }
        @Override public boolean contains(String key) {
            synchronized (ProfilesManager.this) {
                Map<String, Object> patch = patch();
                return (patch != null && patch.containsKey(key)) || base.contains(key);
            }
        }
        @Override public Editor edit() { return new OverlayEditor(base.edit()); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
            base.registerOnSharedPreferenceChangeListener(listener);
        }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
            base.unregisterOnSharedPreferenceChangeListener(listener);
        }

        /**
         * Stages an edit while the editor is being built and applies it to the active profile's
         * options only when the base editor is committed or applied. The base editor is called
         * immediately during put/remove/clear, exactly like a regular SharedPreferences editor;
         * the profile map is untouched until commit() succeeds or apply() is called.
         *
         * <p>{@link #clear()} clears the base store like a regular editor and drops the active
         * profile's overrides for the keys that existed in base at that moment. Profile-only
         * options are preserved instead of wiping the whole profile.</p>
         */
        private class OverlayEditor implements Editor {
            private final Editor baseEditor;
            private final Map<String, Object> pending = new LinkedHashMap<>();
            private final Set<String> removals = new LinkedHashSet<>();
            // Keys the base store held when clear() was called. Only those overrides are dropped
            // from the profile: options that live exclusively in the profile are not part of the
            // base store this editor clears and must survive.
            private final Set<String> clearedBaseKeys = new LinkedHashSet<>();

            OverlayEditor(Editor baseEditor) {
                this.baseEditor = baseEditor;
            }

            private Editor stagePut(String key, Object value) {
                removals.remove(key);
                pending.put(key, value);
                return this;
            }

            @Override public Editor putString(String key, String value) {
                if (value == null) return remove(key);
                baseEditor.putString(key, value);
                return stagePut(key, value);
            }
            @Override public Editor putStringSet(String key, Set<String> values) {
                if (values == null) return remove(key);
                Set<String> copy = new LinkedHashSet<>(values);
                baseEditor.putStringSet(key, copy);
                return stagePut(key, copy);
            }
            @Override public Editor putInt(String key, int value) {
                baseEditor.putInt(key, value);
                return stagePut(key, value);
            }
            @Override public Editor putLong(String key, long value) {
                baseEditor.putLong(key, value);
                return stagePut(key, value);
            }
            @Override public Editor putFloat(String key, float value) {
                baseEditor.putFloat(key, value);
                return stagePut(key, value);
            }
            @Override public Editor putBoolean(String key, boolean value) {
                baseEditor.putBoolean(key, value);
                return stagePut(key, value);
            }
            @Override public Editor remove(String key) {
                pending.remove(key);
                removals.add(key);
                baseEditor.remove(key);
                return this;
            }
            @Override public Editor clear() {
                pending.clear();
                removals.clear();
                clearedBaseKeys.clear();
                synchronized (ProfilesManager.this) {
                    clearedBaseKeys.addAll(base.getAll().keySet());
                }
                baseEditor.clear();
                return this;
            }
            @Override public boolean commit() {
                boolean result = baseEditor.commit();
                if (result) {
                    finish();
                }
                return result;
            }
            @Override public void apply() {
                baseEditor.apply();
                finish();
            }

            /**
             * Pushes the staged edit into the active profile's options and persists/notifies only
             * when a value actually changed. Called once per commit()/apply(), never while building
             * the editor.
             */
            private void finish() {
                if (pending.isEmpty() && removals.isEmpty() && clearedBaseKeys.isEmpty()) {
                    return;
                }
                boolean changed = false;
                synchronized (ProfilesManager.this) {
                    Map<String, Object> patch = patch();
                    if (patch != null) {
                        // clear() on the overlay clears the base store and drops the profile
                        // overrides for keys that existed in base; profile-only options stay.
                        for (String key : clearedBaseKeys) {
                            if (patch.remove(key) != null) {
                                changed = true;
                            }
                        }
                        for (String key : removals) {
                            if (patch.remove(key) != null) {
                                changed = true;
                            }
                        }
                        for (Map.Entry<String, Object> entry : pending.entrySet()) {
                            Object previous = patch.put(entry.getKey(), entry.getValue());
                            if (previous == null || !previous.equals(entry.getValue())) {
                                changed = true;
                            }
                        }
                    }
                }
                if (changed) {
                    saveIfPossible();
                    notifyListeners();
                }
            }
        }
    }

    private synchronized boolean saveIfPossible() {
        if (appContext != null) {
            return save(appContext);
        }
        return false;
    }
}
