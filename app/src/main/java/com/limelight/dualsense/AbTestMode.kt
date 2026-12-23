package com.limelight.dualsense

import android.content.Context
import androidx.preference.PreferenceManager
import com.limelight.BuildConfig

/**
 * Compile-time A/B test mode baked into a test APK.
 *
 * "native" force-disables the custom Artemis bridge and enables the app's
 * native DualSense/audio-haptics preferences. "bridge" force-enables the
 * custom bridge and disables the native audio/HD-haptics pipeline while
 * preserving the DS5 controller identity request.
 * An ordinary build has an empty AB_MODE and keeps normal user preferences.
 */
object AbTestMode {
    const val NATIVE_ONLY = "native"
    const val BRIDGE_ONLY = "bridge"

    @JvmStatic fun isNativeOnly(): Boolean = BuildConfig.AB_MODE == NATIVE_ONLY
    @JvmStatic fun isBridgeOnly(): Boolean = BuildConfig.AB_MODE == BRIDGE_ONLY

    @JvmStatic fun applyDefaults(context: Context) {
        if (!isNativeOnly() && !isBridgeOnly()) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        val editor = prefs.edit()
        if (isNativeOnly()) {
            editor.putBoolean(BridgeFeatureFlags.CUSTOM_BRIDGE_ENABLED_KEY, false)
            editor.putBoolean("native_dualsense_emulation", true)
            editor.putString("dualsense_audio_mode", "auto")
            editor.putString("native_feedback_traffic", "auto")
            editor.putBoolean("dualsense_bluetooth_haptics_experimental", true)
        } else {
            editor.putBoolean(BridgeFeatureFlags.CUSTOM_BRIDGE_ENABLED_KEY, true)
            // Keep the DS5 identity request so Apollo exposes a virtual
            // DualSense; only the native audio/HD-haptics pipeline is off.
            editor.putBoolean("native_dualsense_emulation", true)
            editor.putString("dualsense_audio_mode", "off")
            editor.putString("native_feedback_traffic", "off")
            editor.putBoolean("dualsense_bluetooth_haptics_experimental", false)
        }
        editor.apply()
    }
}
