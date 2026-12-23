package com.limelight.dualsense

import org.junit.Assert.assertEquals
import org.junit.Test

class ControllerEmulationModeTest {
    @Test fun validModesArePreserved() {
        for (mode in listOf("auto", "xbox", "ds4", "ds5")) {
            assertEquals(mode, ControllerEmulationMode.normalize(mode))
        }
    }

    @Test fun missingEmptyUnknownAndWrongCaseFallBackToAuto() {
        for (mode in listOf(null, "", "off", "PS5", "playstation", "99", "AUTO", "DS5", "null")) {
            assertEquals("auto", ControllerEmulationMode.normalize(mode))
        }
    }
}
