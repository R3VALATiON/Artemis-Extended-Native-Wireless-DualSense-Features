package com.limelight.dualsense

import android.content.Context

/**
 * Software-only trigger-effect tests for a DualSense paired directly with Android.
 * Effect byte layouts follow the DS5_Bridge companion/bt.cpp reference
 * (SundayMoments/DS5_Bridge, derived from awalol/DS5Dongle); no external adapter
 * or companion interface is involved because DirectDualSenseBt writes the HID
 * reports directly to Android's BluetoothHidHost.
 */
object DirectDualSenseBtTriggerTest {
    private const val EFFECT_FEEDBACK = 0x21
    private const val EFFECT_WEAPON = 0x25
    private const val EFFECT_VIBRATION = 0x26

    /** Converts a user-facing 1..100 strength into the trigger's 1..8 zone code. */
    private fun strengthValue(percent: Int): Int = (percent.coerceIn(1, 100) * 8 / 100).coerceIn(1, 8)

    /**
     * Builds the 10 parameter bytes after the effect-type byte. Feedback and
     * vibration use per-zone active and amplitude bitmasks; weapon uses only
     * two zone bits plus a strength nibble. Layout follows the DS5_Bridge
     * companion reference in src/bt.cpp (no Pico hardware is required here
     * because DirectDualSenseBt writes the final HID report directly).
     */
    private fun zonesData(position: Int, strength: Int): ByteArray {
        val active = IntArray(10)
        for (zone in position..9) active[zone] = 1
        var activeZones = 0
        var forceZones = 0
        for (zone in 0..9) {
            activeZones = activeZones or (active[zone] shl zone)
            forceZones = forceZones or ((strength - 1) shl (3 * zone))
        }
        return byteArrayOf(
            (activeZones and 0xff).toByte(), ((activeZones shr 8) and 0xff).toByte(),
            (forceZones and 0xff).toByte(), ((forceZones shr 8) and 0xff).toByte(),
            ((forceZones shr 16) and 0xff).toByte(), ((forceZones shr 24) and 0xff).toByte(),
            0, 0, 0, 0,
        )
    }

    private fun feedbackData(strengthPercent: Int): ByteArray =
        zonesData(3, strengthValue(strengthPercent))

    private fun weaponData(strengthPercent: Int): ByteArray {
        val start = 2
        val end = 7
        val strength = strengthValue(strengthPercent)
        val zones = (1 shl start) or (1 shl end)
        return byteArrayOf((zones and 0xff).toByte(), ((zones shr 8) and 0xff).toByte(),
            (strength - 1).toByte(), 0, 0, 0, 0, 0, 0, 0)
    }

    private fun vibrationData(strengthPercent: Int): ByteArray {
        val data = zonesData(3, strengthValue(strengthPercent))
        data[9] = 18 // frequency preset used by the DS5_Bridge vibration test
        return data
    }

    private fun effectForMode(mode: Int, strengthPercent: Int): Pair<Int, ByteArray> = when (mode) {
        1 -> EFFECT_WEAPON to weaponData(strengthPercent)
        2 -> EFFECT_VIBRATION to vibrationData(strengthPercent)
        3 -> EFFECT_WEAPON to weaponData(strengthPercent)
        else -> EFFECT_FEEDBACK to feedbackData(strengthPercent)
    }

    /** Applies one of the three built-in companion-style test modes to both triggers. */
    @JvmStatic fun applyBuiltIn(context: Context, mode: Int, strengthPercent: Int): Boolean {
        return applyBuiltIn(context, mode, strengthPercent, 0)
    }

    /** [target] is 0 = both, 1 = L2 only, 2 = R2 only. */
    @JvmStatic fun applyBuiltIn(context: Context, mode: Int, strengthPercent: Int,
                                target: Int): Boolean {
        val (type, data) = effectForMode(mode, strengthPercent)
        val leftActive = target == 0 || target == 1
        val rightActive = target == 0 || target == 2
        return DirectDualSenseBt.setAdaptiveTriggerEffects(context, 0x0c,
            if (leftActive) type.toByte() else 0.toByte(),
            if (rightActive) type.toByte() else 0.toByte(),
            if (leftActive) data else null,
            if (rightActive) data else null)
    }

    /** Maps the existing Controller test tools modes: 0 off, 1 resistance, 2 vibration. */
    @JvmStatic fun applySimpleModes(context: Context, leftMode: Int, rightMode: Int,
                                    strengthPercent: Int): Boolean {
        fun forMode(mode: Int): Pair<Int, ByteArray?> = when (mode) {
            1 -> EFFECT_FEEDBACK to feedbackData(strengthPercent)
            2 -> EFFECT_VIBRATION to vibrationData(strengthPercent)
            else -> 0 to null
        }
        val left = forMode(leftMode)
        val right = forMode(rightMode)
        return DirectDualSenseBt.setAdaptiveTriggerEffects(context, 0x0c,
            left.first.toByte(), right.first.toByte(), left.second, right.second)
    }

    /** Sends the hardware "trigger off" effect so no test resistance remains. */
    @JvmStatic fun reset(context: Context): Boolean =
        DirectDualSenseBt.setAdaptiveTriggerEffects(context, 0x0c, 0, 0, null, null)
}
