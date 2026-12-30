package com.limelight.dualsense.usb

import android.hardware.usb.UsbConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Descriptor rules of the public-API USB transport. Mirrors the selection in
 * DualSenseWiredOutput (any HID interface) and DualSenseAudioBridge
 * (AUDIO class, streaming subclass 2, non-zero alternate setting, OUT ISO
 * endpoint with the largest packet size).
 */
class UsbCapabilitiesTest {
    private fun ep(direction: Int, type: Int, maxPacketSize: Int) =
        UsbEndpointDescriptor(direction, type, maxPacketSize)

    private fun iface(
        interfaceClass: Int,
        interfaceSubclass: Int = 0,
        alternateSetting: Int = 0,
        vararg endpoints: UsbEndpointDescriptor,
    ) = UsbInterfaceDescriptor(interfaceClass, interfaceSubclass, alternateSetting, endpoints.toList())

    // Typical wired DualSense (CUH-ZCT2 / Edge) descriptor shape:
    // HID interface, audio control interface, audio streaming alt 0 (no
    // endpoints) and alt 1 with the isochronous OUT endpoint.
    private val wiredDualSense = listOf(
        iface(UsbConstants.USB_CLASS_HID),
        iface(UsbConstants.USB_CLASS_AUDIO, 1),
        iface(UsbConstants.USB_CLASS_AUDIO, 2, 0),
        iface(
            UsbConstants.USB_CLASS_AUDIO, 2, 1,
            ep(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC, 192),
            ep(UsbConstants.USB_DIR_IN, UsbConstants.USB_ENDPOINT_XFER_ISOC, 98),
        ),
        iface(UsbConstants.USB_CLASS_VENDOR_SPEC),
    )

    @Test fun wiredDualSenseCanSendHidFeedbackAndNativeUsbAudio() {
        val caps = DualSenseUsbCapabilityDetector.detect(wiredDualSense)
        assertTrue(caps.hasHidInterface)
        assertTrue(caps.canSendHidFeedback)
        assertTrue(caps.hasIsochronousAudioOut)
        assertTrue(caps.canUseNativeUsbAudio)
        assertEquals(192, caps.maxIsoAudioOutPacketSize)
    }

    @Test fun hidOnlyDeviceCanRumbleButHasNoNativeUsbAudio() {
        val caps = DualSenseUsbCapabilityDetector.detect(
            listOf(iface(UsbConstants.USB_CLASS_HID)),
        )
        assertTrue(caps.canSendHidFeedback)
        assertFalse(caps.canUseNativeUsbAudio)
        assertEquals(0, caps.maxIsoAudioOutPacketSize)
    }

    @Test fun alternateSettingZeroIsNeverTreatedAsAnAudioTarget() {
        val caps = DualSenseUsbCapabilityDetector.detect(
            listOf(
                iface(UsbConstants.USB_CLASS_HID),
                iface(
                    UsbConstants.USB_CLASS_AUDIO, 2, 0,
                    ep(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC, 192),
                ),
            ),
        )
        assertTrue(caps.canSendHidFeedback)
        assertFalse(caps.canUseNativeUsbAudio)
    }

    @Test fun isochronousInputOnlyDoesNotEnableTheOutputRoute() {
        val caps = DualSenseUsbCapabilityDetector.detect(
            listOf(
                iface(
                    UsbConstants.USB_CLASS_AUDIO, 2, 1,
                    ep(UsbConstants.USB_DIR_IN, UsbConstants.USB_ENDPOINT_XFER_ISOC, 98),
                ),
            ),
        )
        assertFalse(caps.canSendHidFeedback)
        assertFalse(caps.canUseNativeUsbAudio)
    }

    @Test fun interruptOutIsNotIsochronousAudio() {
        val caps = DualSenseUsbCapabilityDetector.detect(
            listOf(
                iface(
                    UsbConstants.USB_CLASS_AUDIO, 2, 1,
                    ep(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_INT, 64),
                ),
            ),
        )
        assertFalse(caps.canUseNativeUsbAudio)
    }

    @Test fun largestIsochronousOutPacketWinsAcrossAlternateSettings() {
        val caps = DualSenseUsbCapabilityDetector.detect(
            listOf(
                iface(
                    UsbConstants.USB_CLASS_AUDIO, 2, 1,
                    ep(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC, 192),
                ),
                iface(
                    UsbConstants.USB_CLASS_AUDIO, 2, 2,
                    ep(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC, 384),
                    ep(UsbConstants.USB_DIR_OUT, UsbConstants.USB_ENDPOINT_XFER_ISOC, 64),
                ),
            ),
        )
        assertTrue(caps.canUseNativeUsbAudio)
        assertEquals(384, caps.maxIsoAudioOutPacketSize)
    }

    @Test fun emptyDescriptorsReportNoCapabilities() {
        val caps = DualSenseUsbCapabilityDetector.detect(emptyList())
        assertFalse(caps.hasHidInterface)
        assertFalse(caps.canUseNativeUsbAudio)
        assertEquals(0, caps.maxIsoAudioOutPacketSize)
        assertTrue(caps.summary().contains("not found"))
    }

    @Test fun summaryMentionsAvailableRoutesAndPacketSize() {
        val caps = DualSenseUsbCapabilityDetector.detect(wiredDualSense)
        val summary = caps.summary()
        assertTrue(summary.contains("HID feedback report"))
        assertTrue(summary.contains("available"))
        assertTrue(summary.contains("192 B"))
    }

    @Test fun transportDescriptorsExposeThePublicUsbAndExperimentalBluetoothBoundary() {
        val usb = DualSenseHapticsTransports.usb(null)
        assertEquals("USB (public API)", usb.label)
        assertFalse(usb.usesHiddenAndroidApis)
        assertTrue(usb.capabilitiesSummary().contains("no wired DualSense"))

        val bluetooth = DualSenseHapticsTransports.bluetoothHid()
        assertEquals("Bluetooth HID (experimental, hidden API)", bluetooth.label)
        assertTrue(bluetooth.usesHiddenAndroidApis)
        assertTrue(bluetooth.capabilitiesSummary().contains("Bluetooth HID host"))

        val rows = DualSenseHapticsTransports.diagnosticsRows(null)
        assertTrue(rows.lines().any { it.startsWith("USB (public API):") })
        assertTrue(rows.lines().any { it.startsWith("Bluetooth HID (experimental, hidden API):") })
        assertEquals(2, DualSenseHapticsTransports.all(null).size)
    }
}
