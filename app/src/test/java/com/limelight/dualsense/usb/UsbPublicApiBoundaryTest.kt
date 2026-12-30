package com.limelight.dualsense.usb

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The usb package is the public-API reference path. It must not grow a
 * dependency on hidden framework APIs (BluetoothHidHost reflection,
 * HiddenApiBypass, BluetoothAdapter/BluetoothDevice reflection, root shell
 * helpers) — those belong to the experimental Bluetooth code in
 * `com.limelight.dualsense` or to the external USB-HCI adapter bridge.
 */
class UsbPublicApiBoundaryTest {
    private val sourceDir = File("src/main/java/com/limelight/dualsense/usb")

    private val forbidden = listOf(
        "HiddenApiBypass",
        "org.lsposed",
        "BluetoothHidHost",
        "android.bluetooth",
        "BluetoothAdapter",
        "BluetoothDevice",
        "getDeclaredMethod",
        "SuShell",
        "su -c",
    )

    private fun sources(): List<File> {
        assertTrue("USB package source directory is missing: ${sourceDir.absolutePath}", sourceDir.isDirectory)
        val files = sourceDir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
        assertTrue("No USB sources found in ${sourceDir.absolutePath}", files.isNotEmpty())
        return files
    }

    @Test fun usbPackageExistsAndContainsTheWiredOutputTransport() {
        val names = sources().map { it.name }.toSet()
        assertTrue(names.contains("DualSenseWiredOutput.kt"))
        assertTrue(names.contains("DualSenseUsbRouteSelector.kt"))
        assertTrue(names.contains("DualSenseUsbCapabilities.kt"))
        assertTrue(names.contains("DualSenseHapticsTransport.kt"))
    }

    @Test fun usbPackageUsesNoHiddenFrameworkApis() {
        val violations = mutableListOf<String>()
        for (file in sources()) {
            val text = file.readText()
            for (token in forbidden) {
                if (text.contains(token)) violations += "${file.name} references '$token'"
            }
        }
        assertTrue("USB public-API boundary broken:\n" + violations.joinToString("\n"), violations.isEmpty())
    }

    @Test fun usbPackageOnlyImportsAllowedPublicAndroidUsbAndInternalHelpers() {
        val allowedAndroidImports = setOf(
            "android.app.PendingIntent",
            "android.content.BroadcastReceiver",
            "android.content.Context",
            "android.content.Intent",
            "android.content.IntentFilter",
            "android.hardware.usb.UsbConstants",
            "android.hardware.usb.UsbDevice",
            "android.hardware.usb.UsbDeviceConnection",
            "android.hardware.usb.UsbEndpoint",
            "android.hardware.usb.UsbInterface",
            "android.hardware.usb.UsbManager",
            "android.os.Build",
            "android.os.SystemClock",
        )
        val unexpected = mutableListOf<String>()
        for (file in sources()) {
            file.readLines()
                .filter { it.startsWith("import android.") }
                .map { it.removePrefix("import ").trim() }
                .filterNot { it in allowedAndroidImports }
                .forEach { unexpected += "${file.name}: $it" }
        }
        assertTrue("Unexpected Android imports in usb package:\n" + unexpected.joinToString("\n"), unexpected.isEmpty())
    }

    @Test fun everyUsbSourceDeclaresTheUsbPackage() {
        val wrong = sources().filterNot { file ->
            file.useLines { lines -> lines.firstOrNull { it.startsWith("package ") } == "package com.limelight.dualsense.usb" }
        }.map { it.name }
        assertTrue("Wrong package declaration in: $wrong", wrong.isEmpty())
    }

    @Test fun jvmTargetsAreStillPresent() {
        // JVM bytecode must remain buildable on its own (empty test guard).
        assertFalse(DualSenseHapticsTransports.LABEL_USB.contains("Bluetooth"))
    }
}
