package com.limelight.dualsense.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import com.example.usbbtonandroid.DualSenseOutputConfig
import com.example.usbbtonandroid.DualSenseRumbleProtocol
import com.limelight.LimeLog
import com.limelight.binding.input.driver.DualSenseController
import com.limelight.dualsense.BridgeFeatureFlags
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Native HID feedback transport for a DualSense connected directly over USB. */
object DualSenseWiredOutput {
    private const val ACTION_USB_PERMISSION = "com.limelight.DUALSENSE_WIRED_OUTPUT_PERMISSION"
    private const val SONY_VENDOR_ID = 0x054c
    private val PRODUCT_IDS = setOf(0x0ce6, 0x0df2)

    private lateinit var appContext: Context
    private lateinit var usbManager: UsbManager
    private val outputExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "DualSenseWiredOutput").apply { isDaemon = true }
    }
    private val stateLock = Any()
    private var state = DualSenseOutputConfig(red = 0, green = 0, blue = 0, playerLeds = 0)
    private var initialized = false
    @Volatile private var permissionRequestPending = false
    private var headphonesConnected = false
    // Set from the controller's product ID and 0x20 feature report at start().
    // Unknown/newer firmware is handled conservatively by the caller.
    @Volatile private var improvedRumble = false
    private var firmwareCheckedKey = ""
    // This is deliberately separate from host feedback. The DualSense mute
    // button gates client-to-host forwarding, so its LED must remain stable
    // even while the host updates player LEDs, triggers, or lightbar state.
    private var microphoneMuted = false
    @Volatile private var nativeAudioRouteActive = false
    private val diagnosticLock = Any()
    private val diagnosticEvents = ArrayDeque<String>()
    private var outputAttempts = 0L
    private var outputSuccesses = 0L
    private var outputFailures = 0L
    private var lastOutputAtMs = 0L
    private var lastOutputResult = "no output attempted yet"

    private fun recordEventLocked(message: String) {
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        while (diagnosticEvents.size >= 80) diagnosticEvents.removeFirst()
        diagnosticEvents.addLast("$stamp $message")
    }

    private fun noteOutput(success: Boolean, detail: String, recordEvent: Boolean = false) {
        synchronized(diagnosticLock) {
            outputAttempts++
            if (success) outputSuccesses++ else outputFailures++
            lastOutputAtMs = SystemClock.elapsedRealtime()
            lastOutputResult = detail
            if (recordEvent || !success) recordEventLocked((if (success) "OK " else "FAILED ") + detail)
        }
    }

    @JvmStatic fun recordDiagnosticEvent(message: String) {
        synchronized(diagnosticLock) { recordEventLocked(message) }
    }

    @JvmStatic fun getDiagnostics(): String = synchronized(diagnosticLock) {
        val age = if (lastOutputAtMs == 0L) "never" else "${SystemClock.elapsedRealtime() - lastOutputAtMs} ms ago"
        "Wired HID output transport: initialized=$initialized\n" +
            "HID output attempts=$outputAttempts success=$outputSuccesses failed=$outputFailures\n" +
            "Last output: $lastOutputResult ($age)\n" +
            "Permission request pending=$permissionRequestPending; native audio route active=$nativeAudioRouteActive\n" +
            "Rumble mode: ${if (improvedRumble) "improved v2" else "legacy v1"}"
    }

    @JvmStatic fun getEventLog(): String = synchronized(diagnosticLock) {
        if (diagnosticEvents.isEmpty()) "(no wired USB events recorded yet)"
        else diagnosticEvents.joinToString("\n")
    }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_USB_PERMISSION -> {
                    permissionRequestPending = false
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    recordDiagnosticEvent(if (granted) "USB permission granted" else "USB permission denied")
                    if (granted) {
                        sendCurrentState()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    recordDiagnosticEvent("USB device attached")
                    requestUsbPermissionIfNeeded()
                }
            }
        }
    }

    @JvmStatic fun initialize(context: Context) {
        if (!BridgeFeatureFlags.customBridgeEnabled(context.applicationContext)) return
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
            val filter = IntentFilter(ACTION_USB_PERMISSION).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION") appContext.registerReceiver(permissionReceiver, filter)
            }
            initialized = true
            requestUsbPermissionIfNeeded()
        }
    }

    @JvmStatic fun isPermissionRequestPending(): Boolean = permissionRequestPending

    @JvmStatic fun requestUsbPermissionIfNeeded() {
        if (!initialized || permissionRequestPending) return
        val device = findDevice() ?: return
        if (usbManager.hasPermission(device)) return
        permissionRequestPending = true
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(appContext, 0, intent, piFlags)
            try {
                usbManager.requestPermission(device, pending)
                recordDiagnosticEvent("Requested USB permission for " +
                        (device.productName ?: "DualSense USB device"))
            } catch (e: Throwable) {
                permissionRequestPending = false
                LimeLog.warning("DualSense USB permission request failed: ${e.message}")
                recordDiagnosticEvent("USB permission request failed: ${e.message}")
            }
    }

    @JvmStatic fun isDirectDualSense(vendorId: Int, productId: Int): Boolean =
        vendorId == SONY_VENDOR_ID && productId in PRODUCT_IDS

    @JvmStatic fun hasConnectedDevice(): Boolean =
        initialized && findDevice() != null

    @JvmStatic fun sendRumble(lowFrequency: Short, highFrequency: Short): Boolean = update {
        it.copy(leftRumble = (lowFrequency.toInt() ushr 8) and 0xff,
            rightRumble = (highFrequency.toInt() ushr 8) and 0xff)
    }

    /** Forget commanded motors before closing the raw USB connection. */
    @JvmStatic fun clearRumbleState() {
        if (!initialized) return
        synchronized(stateLock) {
            state = state.copy(leftRumble = 0, rightRumble = 0)
        }
    }

    /** Called by the raw USB driver once the controller's feature report was read. */
    @JvmStatic fun setControllerUpdateVersion(productId: Int, updateVersion: Int) {
        improvedRumble = DualSenseRumbleProtocol.supportsImprovedRumble(productId, updateVersion)
    }

    @JvmStatic fun sendLed(red: Byte, green: Byte, blue: Byte): Boolean = update {
        it.copy(red = red.toInt() and 0xff, green = green.toInt() and 0xff,
            blue = blue.toInt() and 0xff)
    }

    @JvmStatic fun setPlayerLeds(mask: Int, micLed: Boolean): Boolean = update {
        it.copy(playerLeds = mask and 0x1f, micLed = micLed)
    }

    @JvmStatic fun setHeadphonesConnected(connected: Boolean): Boolean {
        synchronized(stateLock) { headphonesConnected = connected }
        outputExecutor.execute {
            sendAudioRouteSequence(connected)
            val snapshot = synchronized(stateLock) { state.copy(
                leftTriggerEffect = state.leftTriggerEffect?.copyOf(),
                rightTriggerEffect = state.rightTriggerEffect?.copyOf()) }
            send(snapshot)
        }
        LimeLog.info("DualSense wired audio route: " + if (connected) "headset jack" else "controller speaker")
        return true
    }

    @JvmStatic fun setMicrophoneMuted(muted: Boolean): Boolean {
        synchronized(stateLock) { microphoneMuted = muted }
        sendCurrentState()
        return true
    }

    private fun sendAudioRouteSequence(jack: Boolean) {
        // Exact PS5CTBRO sequence. These must remain separate reports: physical
        // audio route -> music-rumble route -> DSP wake. Combining the valid
        // flags into one output report leaves channels 3/4 asleep on some pads.
        val route = ByteArray(63)
        route[0] = 0x02
        route[1] = 0xf3.toByte()
        route[5] = 0xff.toByte()
        if (!jack) {
            route[6] = 0xff.toByte()
            route[8] = 0xff.toByte()
        }
        val firstRoute = DualSenseController.sendActiveReport(route)
        if (!jack) {
            Thread.sleep(40)
            DualSenseController.sendActiveReport(route)
        }

        val musicRumbleRoute = ByteArray(63)
        musicRumbleRoute[0] = 0x02
        musicRumbleRoute[1] = 0xe0.toByte()
        musicRumbleRoute[5] = 0x7f
        if (jack) {
            musicRumbleRoute[6] = 0x00
            musicRumbleRoute[8] = 0x00
        } else {
            musicRumbleRoute[6] = 0xff.toByte()
            musicRumbleRoute[7] = 0x40
            musicRumbleRoute[8] = 0x30
        }
        val rumbleRoute = DualSenseController.sendActiveReport(musicRumbleRoute)
        Thread.sleep(35)

        val wake = ByteArray(63)
        wake[0] = 0x02
        // Keep the DSP/haptics wake separate from the merged controller
        // state. 0x14 retains lightbar/player validity but deliberately omits
        // bit 0 (mic mute LED), so this helper cannot immediately clear a
        // mute LED value that the merged report just applied.
        wake[2] = 0x14
        wake[39] = 0x03
        wake[42] = 0x02
        wake[44] = 0x24
        val wakeSent = DualSenseController.sendActiveReport(wake)
        Thread.sleep(35)

        // The loud speaker route is the final PS5CTBRO confirmation. The jack
        // path intentionally remains muted on the internal speaker.
        if (!jack) DualSenseController.sendActiveReport(route)
        nativeAudioRouteActive = firstRoute && rumbleRoute && wakeSent
        LimeLog.info("DualSense native audio wake: route=$firstRoute rumble=$rumbleRoute " +
                "wake=$wakeSent jack=$jack")
    }

    private fun sendMusicRumbleWake(): Boolean {
        val wake = ByteArray(63)
        wake[0] = 0x02
        // Do not include the mic-LED valid bit in periodic DSP wake reports.
        wake[2] = 0x14
        wake[39] = 0x03
        wake[42] = 0x02
        wake[44] = 0x24
        return DualSenseController.sendActiveReport(wake)
    }

    @JvmStatic fun reactivateNativeAudioRoute() {
        val jack = synchronized(stateLock) { headphonesConnected }
        sendAudioRouteSequence(jack)
    }

    @JvmStatic fun setAdaptiveTriggerEffects(eventFlags: Byte, leftType: Byte, rightType: Byte,
                                               left: ByteArray?, right: ByteArray?): Boolean = update {
        val leftEffect = it.leftTriggerEffect?.copyOf() ?: ByteArray(11)
        val rightEffect = it.rightTriggerEffect?.copyOf() ?: ByteArray(11)
        if ((eventFlags.toInt() and 0x08) != 0) {
            leftEffect.fill(0)
            leftEffect[0] = leftType
            left?.copyInto(leftEffect, 1, 0, minOf(10, left.size))
        }
        if ((eventFlags.toInt() and 0x04) != 0) {
            rightEffect.fill(0)
            rightEffect[0] = rightType
            right?.copyInto(rightEffect, 1, 0, minOf(10, right.size))
        }
        it.copy(leftTriggerEffect = leftEffect, rightTriggerEffect = rightEffect)
    }

    /** Manual settings-screen trigger modes; 0=off, 1=resistance, 2=vibration. */
    @JvmStatic fun setTestAdaptiveTriggers(leftMode: Int, rightMode: Int, strengthPercent: Int): Boolean {
        if (!initialized) return false
        val strength = strengthPercent.coerceIn(0, 100) * 255 / 100
        fun effect(mode: Int): ByteArray? = when (mode) {
            1 -> ByteArray(11).also {
                it[0] = 0x01
                it[2] = strength.toByte()
            }
            2 -> ByteArray(11).also {
                val amplitude = (strengthPercent.coerceIn(0, 100) * 7 / 100).coerceAtLeast(1)
                it[0] = 0x27
                it[1] = 0xff.toByte()
                it[2] = 0x03
                it[3] = (amplitude or (amplitude shl 3)).toByte()
                it[4] = 0x40
                it[5] = 0x04
            }
            else -> null
        }
        val left = effect(leftMode)
        val right = effect(rightMode)
        return update { it.copy(leftTriggerEffect = left, rightTriggerEffect = right) }
    }

    private fun update(transform: (DualSenseOutputConfig) -> DualSenseOutputConfig): Boolean {
        if (!initialized) return false
        synchronized(stateLock) { state = transform(state) }
        sendCurrentState()
        return findDevice() != null
    }

    private fun sendCurrentState() {
        if (!initialized) return
        val snapshot = synchronized(stateLock) { state.copy(
            leftTriggerEffect = state.leftTriggerEffect?.copyOf(),
            rightTriggerEffect = state.rightTriggerEffect?.copyOf()) }
        outputExecutor.execute { send(snapshot) }
    }

    private fun send(config: DualSenseOutputConfig) {
        var report = buildReport(config)
        if (DualSenseController.sendActiveReport(report)) {
            // PS5CTBRO keeps the native 3/4 music-rumble path alive with a
            // separate wake report after every merged HID output. LED, trigger,
            // and host feedback reports can otherwise leave the DSP path asleep.
            if (nativeAudioRouteActive) sendMusicRumbleWake()
            noteOutput(true, "interrupt OUT via active raw USB driver")
            return
        }
        val device = findDevice()
        if (device == null) {
            noteOutput(false, "no matching Sony USB device")
            return
        }
        if (!usbManager.hasPermission(device)) {
            noteOutput(false, "USB permission not granted", true)
            requestPermission(device)
            return
        }
        val hid = (0 until device.interfaceCount).map { device.getInterface(it) }.firstOrNull {
            it.interfaceClass == UsbConstants.USB_CLASS_HID
        }
        if (hid == null) {
            noteOutput(false, "no HID interface found on USB device", true)
            return
        }
        val connection = usbManager.openDevice(device)
        if (connection == null) {
            noteOutput(false, "UsbManager.openDevice returned null", true)
            return
        }
        var claimed = false
        try {
            // Android usbhid owns HID interface 3 and rejects class requests with
            // EBUSY until we claim it. Claim only for this short settings/test
            // transfer and release immediately so Android can reattach input.
            claimed = connection.claimInterface(hid, true)
            if (!claimed) {
                LimeLog.warning("DualSense wired HID output failed: could not claim HID interface")
                noteOutput(false, "could not claim HID interface ${hid.id}", true)
                return
            }
            val deviceKey = "${device.deviceId}:${device.deviceName}"
            if (deviceKey != firmwareCheckedKey) {
                val version = readUpdateVersion(connection, hid)
                setControllerUpdateVersion(device.productId, version)
                firmwareCheckedKey = deviceKey
                recordDiagnosticEvent(String.format(Locale.US,
                    "Firmware feature version 0x%04x -> classic rumble %s",
                    version, if (improvedRumble) "v2" else "v1"))
                report = buildReport(config)
            }
            // SET_REPORT carries the report ID in wValue; its data stage contains
            // only the report body. DS5_Bridge's tud_hid_set_report_cb (src/main.cpp,
            // SundayMoments/DS5_Bridge, derived from awalol/DS5Dongle) documents
            // that TinyUSB strips the report ID here, as Windows HID stacks do.
            // Sending report[0] again shifts every field by one byte.
            val payload = report.copyOfRange(1, report.size)
            val sent = connection.controlTransfer(
                UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_CLASS or 0x01,
                0x09, (0x02 shl 8) or 0x02, hid.id,
                payload, payload.size, 250)
            if (sent != payload.size) {
                LimeLog.warning("DualSense wired HID output failed: $sent/${payload.size}")
                noteOutput(false, "SET_REPORT HID ${hid.id} returned $sent/${payload.size}", true)
            } else {
                noteOutput(true, "SET_REPORT HID ${hid.id} ${payload.size} B", true)
            }
        } catch (e: Throwable) {
            LimeLog.warning("DualSense wired HID output error: ${e.message}")
            noteOutput(false, "HID output error: ${e.message}", true)
        } finally {
            if (claimed) {
                try { connection.releaseInterface(hid) } catch (_: Throwable) { }
            }
            connection.close()
        }
    }

    private fun buildReport(config: DualSenseOutputConfig): ByteArray {
        val report = ByteArray(63)
        report[0] = 0x02
        // Enable compatible rumble, both adaptive triggers, mic LED, audio routing,
        // lightbar and player LEDs. The state is merged so one host event never
        // clears an unrelated effect from a previous event.
        // Keep the native ISO/audio path enabled, but temporarily select the
        // compatible motors while a traditional rumble command is non-zero.
        // A zero-motor update restores the pure native HD haptics selection.
        val compatibleRumbleActive = config.leftRumble != 0 || config.rightRumble != 0
        report[1] = DualSenseRumbleProtocol.validFlag0(
            0xFC, compatibleRumbleActive, improvedRumble).toByte()
        report[2] = 0x15
        report[3] = config.rightRumble.coerceIn(0, 255).toByte()
        report[4] = config.leftRumble.coerceIn(0, 255).toByte()
        val jack = synchronized(stateLock) { headphonesConnected }
        report[5] = if (jack) 0x7f else 0x00
        report[6] = if (jack) 0x00 else 0xff.toByte()
        report[7] = 0x40
        report[8] = if (jack) 0x00 else 0xff.toByte()
        report[9] = if (synchronized(stateLock) { microphoneMuted }) 1 else 0
        writeTrigger(report, 11, config.rightTriggerEffect)
        writeTrigger(report, 22, config.leftTriggerEffect)
        report[39] = DualSenseRumbleProtocol.validFlag2(
            0x03, compatibleRumbleActive, improvedRumble).toByte()
        report[42] = 0x02
        report[43] = 0
        report[44] = ((config.playerLeds and 0x1f) or 0x20).toByte()
        report[45] = config.red.coerceIn(0, 255).toByte()
        report[46] = config.green.coerceIn(0, 255).toByte()
        report[47] = config.blue.coerceIn(0, 255).toByte()
        return report
    }

    private fun writeTrigger(report: ByteArray, offset: Int, effect: ByteArray?) {
        repeat(11) { report[offset + it] = 0 }
        effect?.copyInto(report, offset, 0, minOf(11, effect.size))
    }

    private fun findDevice(): UsbDevice? = DualSenseUsbRouteSelector.pick(
        usbManager.deviceList.values,
        DualSenseController.getActiveDevice()?.deviceName,
        { isDirectDualSense(it.vendorId, it.productId) },
        { it.deviceName })

    private fun requestPermission(device: UsbDevice) {
        requestUsbPermissionIfNeeded()
    }

    private fun readUpdateVersion(connection: UsbDeviceConnection, hid: UsbInterface): Int {
        try {
            val data = ByteArray(64)
            val requestType = UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_CLASS or 0x01
            val received = connection.controlTransfer(requestType, 0x01, (0x03 shl 8) or 0x20,
                hid.id, data, data.size, 500)
            if (received >= 46) {
                return (data[44].toInt() and 0xff) or ((data[45].toInt() and 0xff) shl 8)
            }
            recordDiagnosticEvent("Feature version read returned $received bytes; using updated default")
        } catch (e: Throwable) {
            recordDiagnosticEvent("Feature version read failed: ${e.message}; using updated default")
        }
        return 0
    }
}
