package com.limelight.dualsense

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectDualSenseBtSelectorTest {
    private fun pick(names: List<String>) =
        DirectDualSenseBtSelector.pick(names.map { BtHidCandidate(address = null, name = it) })

    @Test fun unrelatedFirstAndNamedDualSensePicksDualSense() {
        val chosen = pick(listOf("BT Keyboard", "MX Master 3S", "DualSense Wireless Controller"))
        assertEquals("DualSense Wireless Controller", chosen?.name)
    }

    @Test fun unrelatedGamepadIsNeverSelectedWithoutDualSenseEvidence() {
        // "Xbox Wireless Controller" used to score +90 through a generic
        // "wireless controller" substring match.
        val xbox = BtHidCandidate(address = "AA:BB:CC:DD:EE:01", name = "Xbox Wireless Controller")
        assertEquals(0, DirectDualSenseBtSelector.score(xbox))
        assertNull(DirectDualSenseBtSelector.pick(listOf(xbox)))
        assertNull(pick(listOf("BT Keyboard", "BT Mouse", "Xbox Wireless Controller")))
    }

    @Test fun emptyListAndBlankNamesReturnNull() {
        assertNull(DirectDualSenseBtSelector.pick(emptyList()))
        assertNull(pick(listOf("", "   ")))
        assertNull(DirectDualSenseBtSelector.pick(listOf(BtHidCandidate(null, null))))
    }

    @Test fun sonyInputMatchBeatsStrongerLookingName() {
        val sony = BtHidCandidate("AA:BB:CC:DD:EE:02", "Renamed BT Gamepad", sonyDualSenseInput = true)
        val nameOnly = BtHidCandidate("AA:BB:CC:DD:EE:03", "DualSense Wireless Controller", sonyDualSenseInput = false)
        assertEquals(1000, DirectDualSenseBtSelector.score(sony))
        assertEquals(100, DirectDualSenseBtSelector.score(nameOnly))
        assertEquals(sony, DirectDualSenseBtSelector.pick(listOf(nameOnly, sony)))
    }

    @Test fun unrelatedActiveGamepadNoLongerCountsAsSonyEvidence() {
        // The InputDevice association lives on the Xbox pad; the DualSense named
        // device has no vendor match yet. The named DualSense must still win.
        val unrelated = BtHidCandidate("AA:BB:CC:DD:EE:01", "Xbox Wireless Controller", sonyDualSenseInput = false)
        val dualSense = BtHidCandidate("AA:BB:CC:DD:EE:02", "DualSense Wireless Controller", sonyDualSenseInput = false)
        assertEquals(dualSense, DirectDualSenseBtSelector.pick(listOf(unrelated, dualSense)))
    }

    @Test fun bareWirelessControllerNameIsLegacyEvidenceButGenericSuffixIsNot() {
        assertEquals(90, DirectDualSenseBtSelector.score(BtHidCandidate(null, "Wireless Controller")))
        assertEquals(90, DirectDualSenseBtSelector.score(BtHidCandidate(null, "SONY Wireless Controller")))
        assertEquals(0, DirectDualSenseBtSelector.score(BtHidCandidate(null, "Xbox Wireless Controller")))
        assertEquals(0, DirectDualSenseBtSelector.score(BtHidCandidate(null, "Wireless Controller Pro")))
        assertEquals(0, DirectDualSenseBtSelector.score(BtHidCandidate(null, "Nintendo Wireless Controller")))
    }

    @Test fun nameEvidenceIsCaseInsensitiveAndSonySpecific() {
        assertEquals(100, DirectDualSenseBtSelector.score(BtHidCandidate(null, "dualsense wireless controller")))
        assertEquals(100, DirectDualSenseBtSelector.score(BtHidCandidate(null, "  DualSense Edge Wireless Controller ")))
        assertEquals(150, DirectDualSenseBtSelector.score(BtHidCandidate(null, "PlayStation DualSense Wireless Controller")))
        assertEquals(50, DirectDualSenseBtSelector.score(BtHidCandidate(null, "PlayStation Controller")))
        assertEquals(0, DirectDualSenseBtSelector.score(BtHidCandidate(null, "Switch Pro Controller")))
    }

    @Test fun twoDualSensePadsPickTheFirstListedDeterministically() {
        val first = BtHidCandidate("AA:BB:CC:DD:EE:10", "DualSense Wireless Controller", sonyDualSenseInput = true)
        val second = BtHidCandidate("AA:BB:CC:DD:EE:11", "DualSense Wireless Controller", sonyDualSenseInput = true)
        assertEquals(first, DirectDualSenseBtSelector.pick(listOf(first, second)))
        val nameOnlyFirst = BtHidCandidate("AA:BB:CC:DD:EE:20", "DualSense Wireless Controller")
        val nameOnlySecond = BtHidCandidate("AA:BB:CC:DD:EE:21", "DualSense Wireless Controller")
        assertEquals(nameOnlyFirst, DirectDualSenseBtSelector.pick(listOf(nameOnlyFirst, nameOnlySecond)))
    }

    @Test fun sonyIdentityAcceptsOnlyDualSenseFamilyVendorProductIds() {
        assertTrue(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0x054c, 0x0ce6))
        assertTrue(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0x054c, 0x0df2))
        // DualShock 4, an unrelated vendor, and empty descriptors are not DualSense.
        assertFalse(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0x054c, 0x05c4))
        assertFalse(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0x054c, 0x09cc))
        assertFalse(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0x045e, 0x0b12))
        assertFalse(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0, 0))
        assertFalse(DirectDualSenseBtSelector.isSonyDualSenseIdentity(0x054c, 0))
    }

    @Test fun evidenceClassSeparatesVerifiedSonyHardwareFromNameHeuristics() {
        assertEquals("sony-vendor-product",
            DirectDualSenseBtSelector.evidence(BtHidCandidate("AA:BB:CC:DD:EE:30", "Wireless Controller", sonyDualSenseInput = true)))
        assertEquals("name-dualsense",
            DirectDualSenseBtSelector.evidence(BtHidCandidate(null, "DualSense Wireless Controller")))
        assertEquals("name-dualsense+playstation",
            DirectDualSenseBtSelector.evidence(BtHidCandidate(null, "PlayStation DualSense Wireless Controller")))
        assertEquals("name-legacy-wireless-controller",
            DirectDualSenseBtSelector.evidence(BtHidCandidate(null, "Wireless Controller")))
        assertEquals("name-playstation",
            DirectDualSenseBtSelector.evidence(BtHidCandidate(null, "PlayStation Controller")))
        assertEquals("none", DirectDualSenseBtSelector.evidence(BtHidCandidate(null, "Xbox Wireless Controller")))
        assertEquals("none", DirectDualSenseBtSelector.evidence(BtHidCandidate(null, null)))
    }
}
