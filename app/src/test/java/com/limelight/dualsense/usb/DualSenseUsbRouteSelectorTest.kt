package com.limelight.dualsense.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualSenseUsbRouteSelectorTest {
    private data class Dev(val name: String?, val dualsense: Boolean)

    private fun pick(devices: List<Dev>, active: String? = null): Dev? =
        DualSenseUsbRouteSelector.pick(
            devices,
            active,
            { it.dualsense },
            { it.name },
        )

    @Test fun activeDeviceWinsOverTheFirstDualSenseInEnumerationOrder() {
        val first = Dev("/dev/bus/usb/001/002", true)
        val second = Dev("/dev/bus/usb/001/003", true)
        assertEquals(second, pick(listOf(first, second), active = second.name))
    }

    @Test fun activeDeviceAlsoWinsWhenItIsNotAContiguousFirstOrLastEntry() {
        val hub = Dev("/dev/bus/usb/001/001", false)
        val first = Dev("/dev/bus/usb/001/002", true)
        val active = Dev("/dev/bus/usb/002/004", true)
        assertEquals(active, pick(listOf(hub, first, active), active = active.name))
    }

    @Test fun withoutAnActiveDriverTheFirstDualSenseIsChosenAsBefore() {
        val first = Dev("/dev/bus/usb/001/002", true)
        val second = Dev("/dev/bus/usb/001/003", true)
        assertEquals(first, pick(listOf(first, second)))
    }

    @Test fun anActiveNameThatIsNoLongerAttachedFallsBackToTheFirstDualSense() {
        val first = Dev("/dev/bus/usb/001/002", true)
        val second = Dev("/dev/bus/usb/001/003", true)
        assertEquals(first, pick(listOf(first, second), active = "/dev/bus/usb/009/009"))
    }

    @Test fun nonDualSenseDevicesAreSkippedBeforeMatchingTheActiveName() {
        val keyboard = Dev("/dev/bus/usb/001/002", false)
        val dualsense = Dev("/dev/bus/usb/001/003", true)
        assertEquals(dualsense, pick(listOf(keyboard, dualsense), active = dualsense.name))
        assertEquals(dualsense, pick(listOf(keyboard, dualsense)))
    }

    @Test fun anActiveNameThatBelongsToANonDualSenseIsNeverReturned() {
        val keyboard = Dev("/dev/bus/usb/001/002", false)
        val dualsense = Dev("/dev/bus/usb/001/003", true)
        assertEquals(dualsense, pick(listOf(keyboard, dualsense), active = keyboard.name))
    }

    @Test fun activeDriverWithOnlyNonDualSenseDevicesReturnsNull() {
        val keyboard = Dev("/dev/bus/usb/001/002", false)
        assertNull(pick(listOf(keyboard), active = keyboard.name))
    }

    @Test fun blankActiveNameDoesNotMatchAnUnnamedDevice() {
        val first = Dev("/dev/bus/usb/001/002", true)
        val unnamed = Dev(null, true)
        assertEquals(first, pick(listOf(first, unnamed), active = ""))
    }

    @Test fun noCandidatesOrNoDualSenseIdentityReturnsNull() {
        assertNull(pick(emptyList()))
        assertNull(pick(listOf(Dev("/dev/bus/usb/001/002", false)), active = "/dev/bus/usb/001/002"))
    }
}
