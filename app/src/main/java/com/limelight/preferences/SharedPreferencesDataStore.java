package com.limelight.preferences;

import android.content.SharedPreferences;

import androidx.preference.PreferenceDataStore;

import java.util.Set;

/**
 * Routes androidx.preference reads and writes to a supplied SharedPreferences instance.
 *
 * Used so the settings screen reads and edits the effective preferences (the active profile
 * overlaid on the base preferences) instead of bypassing the profile with the raw defaults.
 */
public class SharedPreferencesDataStore extends PreferenceDataStore {
    private final SharedPreferences prefs;

    public SharedPreferencesDataStore(SharedPreferences prefs) {
        this.prefs = prefs;
    }

    @Override public void putString(String key, String value) { prefs.edit().putString(key, value).apply(); }
    @Override public void putStringSet(String key, Set<String> values) { prefs.edit().putStringSet(key, values).apply(); }
    @Override public void putInt(String key, int value) { prefs.edit().putInt(key, value).apply(); }
    @Override public void putLong(String key, long value) { prefs.edit().putLong(key, value).apply(); }
    @Override public void putFloat(String key, float value) { prefs.edit().putFloat(key, value).apply(); }
    @Override public void putBoolean(String key, boolean value) { prefs.edit().putBoolean(key, value).apply(); }

    @Override public String getString(String key, String defValue) { return prefs.getString(key, defValue); }
    @Override public Set<String> getStringSet(String key, Set<String> defValues) { return prefs.getStringSet(key, defValues); }
    @Override public int getInt(String key, int defValue) { return prefs.getInt(key, defValue); }
    @Override public long getLong(String key, long defValue) { return prefs.getLong(key, defValue); }
    @Override public float getFloat(String key, float defValue) { return prefs.getFloat(key, defValue); }
    @Override public boolean getBoolean(String key, boolean defValue) { return prefs.getBoolean(key, defValue); }
}
