package com.limelight.dualsense.usb

import android.hardware.usb.UsbDevice

/**
 * Public description of one haptics/controller feedback transport.
 *
 * The wired USB transport is the reference implementation: it uses only
 * documented Android APIs ([android.hardware.usb.UsbManager],
 * [android.hardware.usb.UsbDeviceConnection]) and standard HID class requests.
 * Bluetooth HID output on the DualSense is different: Android has no public
 * output-report API for the system-owned Bluetooth HID host, so that transport
 * is opt-in and experimental and stays in `com.limelight.dualsense`.
 */
interface DualSenseHapticsTransport {
    /** Stable id for logs/tests. */
    val id: String

    /** Human-readable label used as the first column of the diagnostic rows. */
    val label: String

    /** True only for transports that rely on hidden framework APIs. */
    val usesHiddenAndroidApis: Boolean

    /** Current capability summary (one line). */
    fun capabilitiesSummary(): String
}

/** Immutable value implementation of [DualSenseHapticsTransport]. */
data class HapticsTransportInfo(
    override val id: String,
    override val label: String,
    override val usesHiddenAndroidApis: Boolean,
    private val summary: String,
) : DualSenseHapticsTransport {
    override fun capabilitiesSummary(): String = summary
}

/**
 * The supported feedback transports, exposed for the Diagnostics panel and for
 * anyone building their own client on top of the public USB path.
 */
object DualSenseHapticsTransports {
    const val ID_USB = "usb_public_api"
    const val LABEL_USB = "USB (public API)"
    const val ID_BLUETOOTH_HID = "bluetooth_hid_experimental"
    const val LABEL_BLUETOOTH_HID = "Bluetooth HID (experimental, hidden API)"

    /** Wired USB is public-API only: HID feedback over UsbManager + optional native USB audio. */
    @JvmStatic fun usb(device: UsbDevice?): DualSenseHapticsTransport = HapticsTransportInfo(
        id = ID_USB,
        label = LABEL_USB,
        usesHiddenAndroidApis = false,
        summary = if (device == null) {
            "no wired DualSense enumerated"
        } else {
            String.format(java.util.Locale.US, "%04x:%04x — %s",
                device.vendorId, device.productId, DualSenseUsbCapabilityDetector.detect(device).summary())
        },
    )

    /** Bluetooth HID haptics is opt-in, experimental and depends on hidden framework APIs. */
    @JvmStatic fun bluetoothHid(): DualSenseHapticsTransport = HapticsTransportInfo(
        id = ID_BLUETOOTH_HID,
        label = LABEL_BLUETOOTH_HID,
        usesHiddenAndroidApis = true,
        summary = "opt-in only — needs the hidden Bluetooth HID host profile proxy via reflection",
    )

    /** All transports, in the order the diagnostics panel lists them. */
    @JvmStatic fun all(usbDevice: UsbDevice?): List<DualSenseHapticsTransport> =
        listOf(usb(usbDevice), bluetoothHid())

    /** Two labelled rows for the Diagnostics panel, one per transport. */
    @JvmStatic fun diagnosticsRows(usbDevice: UsbDevice?): String =
        all(usbDevice).joinToString("\n") { "${it.label}: ${it.capabilitiesSummary()}" }
}
