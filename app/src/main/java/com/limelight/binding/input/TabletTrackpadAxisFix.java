package com.limelight.binding.input;

/**
 * Axes workaround for the Book Cover Keyboard touchpad on the Galaxy Tab S6 Wi-Fi.
 *
 * Android reports that touchpad's relative motion rotated 90 degrees clockwise: moving a
 * finger up moves the pointer right. The app's pointer capture path forwards those deltas
 * directly, so undo the rotation before they are sent to the host.
 *
 * Only axis deltas are handled here. Buttons and absolute coordinates are unaffected.
 */
public final class TabletTrackpadAxisFix {
    private static final String AFFECTED_MODEL = "SM-T860";
    private static final String AFFECTED_DEVICE = "gts6lwifi";

    private TabletTrackpadAxisFix() {}

    /**
     * Matches the Wi-Fi Galaxy Tab S6 by model name, with the hardware device name as a
     * fallback for builds that expose a different marketing model string.
     */
    public static boolean isAffectedTablet(String model, String device) {
        return AFFECTED_MODEL.equalsIgnoreCase(normalize(model)) ||
                AFFECTED_DEVICE.equalsIgnoreCase(normalize(device));
    }

    /** Corrected horizontal delta: counter-clockwise rotation swaps in the original Y delta. */
    public static float pointerDeltaX(float rawDeltaX, float rawDeltaY) {
        return rawDeltaY;
    }

    /** Corrected vertical delta: counter-clockwise rotation negates the original X delta. */
    public static float pointerDeltaY(float rawDeltaX, float rawDeltaY) {
        return -rawDeltaX;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
