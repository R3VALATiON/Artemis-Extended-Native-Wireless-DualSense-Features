package com.limelight.dualsense

import com.example.usbbtonandroid.DualSenseBtOutputBuilder
import com.example.usbbtonandroid.DualSenseOutputConfig
import com.example.usbbtonandroid.DualSenseRumbleProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualSenseRumbleProtocolTest {
    @Test fun improvedRumbleEligibilityMatchesSdlPolicy() {
        assertTrue(DualSenseRumbleProtocol.supportsImprovedRumble(0x0df2, 0x0200))
        assertFalse(DualSenseRumbleProtocol.supportsImprovedRumble(0x0ce6, 0x0223))
        assertTrue(DualSenseRumbleProtocol.supportsImprovedRumble(0x0ce6, 0x0224))
        assertTrue(DualSenseRumbleProtocol.supportsImprovedRumble(0x0ce6, 0))
    }

    @Test fun wiredFlagsSelectOnlyOneRumbleMode() {
        assertEquals(0xFE, DualSenseRumbleProtocol.validFlag0(0xFC, true, true))
        assertEquals(0x07, DualSenseRumbleProtocol.validFlag2(0x03, true, true))
        assertEquals(0xFC, DualSenseRumbleProtocol.validFlag0(0xFC, false, true))
        assertEquals(0x03, DualSenseRumbleProtocol.validFlag2(0x03, false, true))
        assertEquals(0xFF, DualSenseRumbleProtocol.validFlag0(0xFC, true, false))
        assertEquals(0x03, DualSenseRumbleProtocol.validFlag2(0x03, true, false))
    }

    @Test fun bluetoothNativeImprovedReportPreservesOtherState() {
        val report = DualSenseBtOutputBuilder.build(
            DualSenseOutputConfig(leftRumble = 0x44, rightRumble = 0x22, red = 0x12),
            sequence = 3, nativeBluetoothAudio = true, improvedRumble = true)
        assertEquals(0x31, report[0].toInt() and 0xff)
        assertEquals(0xFE, report[3].toInt() and 0xff)
        assertEquals(0x22, report[5].toInt() and 0xff)
        assertEquals(0x44, report[6].toInt() and 0xff)
        assertEquals(0x07, report[41].toInt() and 0xff)
        assertEquals(0x12, report[47].toInt() and 0xff)
    }

    @Test fun bluetoothZeroReportClearsBothRumbleModes() {
        val report = DualSenseBtOutputBuilder.build(
            DualSenseOutputConfig(leftRumble = 0, rightRumble = 0),
            sequence = 0, nativeBluetoothAudio = true, improvedRumble = true)
        assertEquals(0xFC, report[3].toInt() and 0xff)
        assertEquals(0x03, report[41].toInt() and 0xff)
    }

    @Test fun bluetoothNonNativeImprovedReportDoesNotAlsoSetLegacyBit() {
        val report = DualSenseBtOutputBuilder.build(
            DualSenseOutputConfig(leftRumble = 0x10, rightRumble = 0x20),
            sequence = 0, nativeBluetoothAudio = false, improvedRumble = true)
        assertEquals(0x0E, report[3].toInt() and 0xff)
        assertEquals(0x07, report[41].toInt() and 0xff)
        val idle = DualSenseBtOutputBuilder.build(
            DualSenseOutputConfig(leftRumble = 0, rightRumble = 0),
            sequence = 0, nativeBluetoothAudio = false, improvedRumble = true)
        assertEquals(0x0C, idle[3].toInt() and 0xff)
        assertEquals(0x03, idle[41].toInt() and 0xff)
    }

    @Test fun legacyBluetoothPathStillUsesCompatibleVibrationBit() {
        val report = DualSenseBtOutputBuilder.build(
            DualSenseOutputConfig(leftRumble = 0x10, rightRumble = 0x20),
            sequence = 0, nativeBluetoothAudio = false, improvedRumble = false)
        assertEquals(0x0F, report[3].toInt() and 0xff)
        assertEquals(0x03, report[41].toInt() and 0xff)
    }
}
