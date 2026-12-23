package com.example.usbbtonandroid

/**
 * DualSense classic-rumble wire flags shared by the wired and Bluetooth builders.
 *
 * The old controller firmware exposes a "compatible vibration" mode (valid_flag0 bit 0).
 * Newer firmware and DualSense Edge add the improved classic-rumble mode
 * (valid_flag2 bit 2).  Only one mode is selected at a time; both require
 * HAPTICS_SELECT (valid_flag0 bit 1) while motors are active.
 */
object DualSenseRumbleProtocol {
    const val PRODUCT_DUALSENSE = 0x0ce6
    const val PRODUCT_DUALSENSE_EDGE = 0x0df2

    // SDL's post-fix enhanced-rumble threshold.  Linux uses the earlier firmware
    // feature gate 0x0215; this intentionally conservative value is the one
    // currently used by SDL's Edge/Bluetooth fix.  Hardware validation may
    // justify relaxing it after testing old firmware.
    const val UPDATE_VERSION_IMPROVED_RUMBLE = 0x0224

    @JvmStatic fun supportsImprovedRumble(productId: Int, updateVersion: Int): Boolean =
        productId == PRODUCT_DUALSENSE_EDGE ||
            updateVersion == 0 || // unknown/unreadable transport: assume updated, as SDL does over BT
            updateVersion >= UPDATE_VERSION_IMPROVED_RUMBLE

    @JvmStatic fun validFlag0(base: Int, active: Boolean, improved: Boolean): Int {
        // Bits 0-1 are owned exclusively by the rumble selection.  Preserve
        // unrelated validity bits (audio routing, LEDs, etc.) from base.
        var flags = base and 0xFC
        if (active) {
            flags = flags or 0x02 // HAPTICS_SELECT
            if (!improved) flags = flags or 0x01 // old COMPATIBLE_VIBRATION
        }
        return flags
    }

    @JvmStatic fun validFlag2(base: Int, active: Boolean, improved: Boolean): Int {
        var flags = base and 0x04.inv()
        if (active && improved) flags = flags or 0x04 // COMPATIBLE_VIBRATION2
        return flags
    }
}
