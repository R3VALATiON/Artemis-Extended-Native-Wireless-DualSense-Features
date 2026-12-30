package com.limelight.dualsense

import android.content.Context
import androidx.preference.PreferenceManager

import com.limelight.profiles.ProfilesManager

/**
 * Temporary A/B switch for the custom Artemis DualSense bridge paths
 * (HCI adapter, wired USB bridge, and direct Bluetooth HID bridge).
 *
 * The upstream/native DualSense path remains controlled by the normal app
 * preferences. Keep this switch default-on for production behaviour; for a
 * native-only A/B run set `artemis_custom_bridge_enabled=false` and restart
 * the app process so the custom services do not initialize.
 */
object BridgeFeatureFlags {
    const val CUSTOM_BRIDGE_ENABLED_KEY = "artemis_custom_bridge_enabled"

    @JvmStatic fun customBridgeEnabled(context: Context): Boolean =
        when {
            AbTestMode.isNativeOnly() -> false
            AbTestMode.isBridgeOnly() -> true
            else -> ProfilesManager.getInstance().getOverlayingSharedPreferences(context)
                .getBoolean(CUSTOM_BRIDGE_ENABLED_KEY, true)
        }
}
