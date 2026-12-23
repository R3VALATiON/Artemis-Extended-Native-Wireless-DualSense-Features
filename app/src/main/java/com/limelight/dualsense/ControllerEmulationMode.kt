package com.limelight.dualsense

/** Normalizes persisted emulation-mode strings before applying the native-disable guard. */
object ControllerEmulationMode {
    @JvmStatic fun normalize(mode: String?): String = when (mode) {
        "auto", "xbox", "ds4", "ds5" -> mode
        else -> "auto"
    }
}
