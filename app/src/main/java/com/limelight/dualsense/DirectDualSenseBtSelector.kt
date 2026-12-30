package com.limelight.dualsense

import java.util.Locale

/**
 * Pure selection rules for the Android BluetoothHidHost transport.
 *
 * The hidden HID proxy lists every connected HID device (keyboard, mouse, other
 * gamepads). Only a Sony DualSense may be addressed with DualSense output reports,
 * so the bridge scores the list explicitly and never falls back to the first entry
 * when no candidate looks like a DualSense. Kept free of Android imports so the
 * rules can be unit tested on the JVM.
 */
internal data class BtHidCandidate(
    val address: String?,
    val name: String?,
    /** True when a Sony DualSense InputDevice with this Bluetooth address is active. */
    val sonyDualSenseInput: Boolean = false,
)

internal object DirectDualSenseBtSelector {
    private const val SONY_VENDOR_ID = 0x054c
    private val DUAL_SENSE_PRODUCT_IDS = setOf(0x0ce6, 0x0df2)
    private const val SCORE_SONY_DUALSENSE_INPUT = 1000
    private const val SCORE_DUALSENSE_NAME = 100
    private const val SCORE_SONY_LEGACY_CONTROLLER_NAME = 90
    private const val SCORE_PLAYSTATION_NAME = 50

    /** Sony vendor/product ids of a DualSense (0x0ce6) or DualSense Edge (0x0df2). */
    fun isSonyDualSenseIdentity(vendorId: Int, productId: Int): Boolean =
        vendorId == SONY_VENDOR_ID && productId in DUAL_SENSE_PRODUCT_IDS

    /**
     * Evidence score for one HID device. A positive score means the device may be
     * addressed as a DualSense. The Sony InputDevice match (1000) always wins over
     * name-only evidence.
     *
     * Name evidence is deliberately Sony-specific. Product names such as
     * "DualSense Wireless Controller" or "PlayStation ..." count. The bare legacy
     * name "Wireless Controller" counts (some Sony firmware exposes only that),
     * but a generic phrase match does not: "Xbox Wireless Controller" is not Sony
     * evidence and must not win just because it contains "wireless controller".
     */
    fun score(candidate: BtHidCandidate): Int {
        if (candidate.sonyDualSenseInput) return SCORE_SONY_DUALSENSE_INPUT
        val name = candidate.name?.trim()?.lowercase(Locale.US) ?: return 0
        if (name.isEmpty()) return 0
        var score = 0
        if (name.contains("dualsense"))
            score += SCORE_DUALSENSE_NAME
        if (name == "wireless controller" || name == "sony wireless controller")
            score += SCORE_SONY_LEGACY_CONTROLLER_NAME
        if (name.contains("playstation"))
            score += SCORE_PLAYSTATION_NAME
        return score
    }

    /**
     * Evidence class of a candidate, for logs and diagnostics. Only "sony-vendor-product" is
     * hardware-verified (active Sony InputDevice with DualSense vendor/product ids). Every
     * "name-*" class is a heuristic: "Wireless Controller" in particular is also used by a
     * DualShock 4 and third-party pads, so it must never be reported as a verified DualSense.
     */
    fun evidence(candidate: BtHidCandidate): String {
        if (candidate.sonyDualSenseInput) return "sony-vendor-product"
        val name = candidate.name?.trim()?.lowercase(Locale.US) ?: return "none"
        if (name.isEmpty()) return "none"
        if (name.contains("dualsense")) {
            return if (name.contains("playstation")) "name-dualsense+playstation" else "name-dualsense"
        }
        if (name == "wireless controller" || name == "sony wireless controller")
            return "name-legacy-wireless-controller"
        if (name.contains("playstation")) return "name-playstation"
        return "none"
    }

    /**
     * Highest scoring likely DualSense, or null when no device has any DualSense
     * evidence. Ties keep the first listed candidate (stable max).
     */
    fun pick(candidates: List<BtHidCandidate>): BtHidCandidate? {
        var best: BtHidCandidate? = null
        var bestScore = 0
        for (candidate in candidates) {
            val candidateScore = score(candidate)
            if (candidateScore > bestScore) {
                best = candidate
                bestScore = candidateScore
            }
        }
        return best
    }
}
