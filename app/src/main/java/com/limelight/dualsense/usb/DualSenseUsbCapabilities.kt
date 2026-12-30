package com.limelight.dualsense.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice

/**
 * Public-API view of what a wired DualSense exposes on its USB descriptors.
 *
 * This file belongs to the `usb` package, which only uses documented Android
 * SDK APIs (`android.hardware.usb.*`). It must never reference hidden-API
 * bridges, hidden Bluetooth HID host reflection or hidden-API bypass helpers —
 * those stay in the experimental Bluetooth package (`com.limelight.dualsense`).
 */

/** One USB endpoint, flattened to the values the haptics routes care about. */
data class UsbEndpointDescriptor(
    val direction: Int,
    val type: Int,
    val maxPacketSize: Int,
)

/** One USB interface alternate setting with its endpoints. */
data class UsbInterfaceDescriptor(
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val alternateSetting: Int,
    val endpoints: List<UsbEndpointDescriptor> = emptyList(),
)

/**
 * What the wired DualSense exposes through public USB descriptors.
 *
 * @property hasHidInterface at least one `USB_CLASS_HID` interface exists. The
 *   HID feedback report (rumble, adaptive triggers, LEDs, mute LED) is sent as
 *   a class `SET_REPORT` control transfer on that interface; no interrupt-OUT
 *   endpoint is required for it on the DualSense.
 * @property hasIsochronousAudioOut a non-zero `USB_CLASS_AUDIO` streaming
 *   alternate setting has an isochronous OUT endpoint. Only then can the
 *   four-channel native USB audio route (`dualsense_iso.cpp`) be started.
 * @property maxIsoAudioOutPacketSize largest isochronous OUT packet on those
 *   alternate settings, in bytes; 0 when there is none.
 */
data class DualSenseUsbCapabilities(
    val hasHidInterface: Boolean,
    val hasIsochronousAudioOut: Boolean,
    val maxIsoAudioOutPacketSize: Int,
) {
    /** Classic rumble, adaptive-trigger effects, lightbar, player/mute LEDs. */
    val canSendHidFeedback: Boolean get() = hasHidInterface

    /** Native four-channel (L/R speaker + L/R haptic actuator) USB audio. */
    val canUseNativeUsbAudio: Boolean get() = hasIsochronousAudioOut

    /** One-line capability summary for the diagnostic panel. */
    fun summary(): String = buildString {
        append("HID feedback report (rumble/triggers/LEDs): ")
        append(if (canSendHidFeedback) "available" else "not found")
        append("; native 4-channel USB audio: ")
        append(if (canUseNativeUsbAudio) "available" else "not found")
        if (canUseNativeUsbAudio) append(" (OUT ISO packet up to $maxIsoAudioOutPacketSize B)")
    }
}

/**
 * Classifies wired DualSense USB descriptors using the same rules as
 * [DualSenseWiredOutput] and the USB-audio route in `DualSenseAudioBridge`:
 * - HID feedback needs an interface with `USB_CLASS_HID`;
 * - native USB audio needs a `USB_CLASS_AUDIO` + subclass 2 (streaming) interface
 *   with `alternateSetting != 0` and an isochronous OUT endpoint; we pick the
 *   non-zero alternate setting with the largest packet size.
 */
object DualSenseUsbCapabilityDetector {
    private const val USB_AUDIO_STREAMING_SUBCLASS = 0x02

    /** Pure descriptor classification — unit-testable without a USB stack. */
    @JvmStatic fun detect(interfaces: List<UsbInterfaceDescriptor>): DualSenseUsbCapabilities {
        val hasHid = interfaces.any { it.interfaceClass == UsbConstants.USB_CLASS_HID }
        val isoOutPackets = interfaces.asSequence()
            .filter {
                it.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                    it.interfaceSubclass == USB_AUDIO_STREAMING_SUBCLASS &&
                    it.alternateSetting != 0
            }
            .flatMap { it.endpoints.asSequence() }
            .filter {
                it.direction == UsbConstants.USB_DIR_OUT &&
                    it.type == UsbConstants.USB_ENDPOINT_XFER_ISOC
            }
            .map { it.maxPacketSize }
            .toList()
        val maxPacket = isoOutPackets.maxOrNull() ?: 0
        return DualSenseUsbCapabilities(
            hasHidInterface = hasHid,
            hasIsochronousAudioOut = isoOutPackets.isNotEmpty(),
            maxIsoAudioOutPacketSize = if (maxPacket > 0) maxPacket else 0,
        )
    }

    /** Reads a real [UsbDevice] using only public `android.hardware.usb` getters. */
    @JvmStatic fun detect(device: UsbDevice): DualSenseUsbCapabilities {
        val interfaces = (0 until device.interfaceCount).map { index ->
            val intf = device.getInterface(index)
            val endpoints = (0 until intf.endpointCount).map { endpointIndex ->
                val ep = intf.getEndpoint(endpointIndex)
                UsbEndpointDescriptor(ep.direction, ep.type, ep.maxPacketSize)
            }
            UsbInterfaceDescriptor(
                interfaceClass = intf.interfaceClass,
                interfaceSubclass = intf.interfaceSubclass,
                alternateSetting = intf.alternateSetting,
                endpoints = endpoints,
            )
        }
        return detect(interfaces)
    }

    /** Hex VID:PID plus capability summary, safe to call with no device. */
    @JvmStatic fun describe(device: UsbDevice?): String {
        if (device == null) return "no wired DualSense enumerated"
        val caps = detect(device)
        return String.format(java.util.Locale.US, "%04x:%04x — %s",
            device.vendorId, device.productId, caps.summary())
    }
}
