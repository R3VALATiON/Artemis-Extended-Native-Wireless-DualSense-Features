package com.limelight.dualsense.usb

/**
 * Picks the USB device that receives the app's DualSense routes when more than one
 * Sony DualSense is attached.
 *
 * The in-app raw driver ([com.limelight.binding.input.driver.DualSenseController])
 * opens exactly one DualSense. USB audio and HID output must target that same
 * device; [android.hardware.usb.UsbManager.deviceList] enumeration order is not a
 * stable ownership signal.
 */
internal object DualSenseUsbRouteSelector {
    /**
     * @param candidates attached USB devices in enumeration order.
     * @param activeDeviceName `UsbDevice.deviceName` of the device currently owned
     *   by the in-app raw driver, or null when no raw controller is running.
     * @param isDualSense identity check for a candidate (Sony vendor + DualSense
     *   product id). Candidates that fail it are never returned, even when their
     *   name matches the active controller.
     * @param deviceName unique USB path of a candidate.
     * @return the active device while it is still present and still passes
     *   [isDualSense]; otherwise the first candidate that passes [isDualSense];
     *   otherwise null.
     */
    fun <T> pick(
        candidates: Collection<T>,
        activeDeviceName: String?,
        isDualSense: (T) -> Boolean,
        deviceName: (T) -> String?,
    ): T? {
        if (activeDeviceName != null) {
            candidates.firstOrNull { isDualSense(it) && deviceName(it) == activeDeviceName }
                ?.let { return it }
        }
        return candidates.firstOrNull(isDualSense)
    }
}
