package com.limelight.dualsense

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.limelight.LimeLog
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.limelight.dualsense.usb.DualSenseWiredOutput
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Android transport for the DS5_Bridge companion protocol (SundayMoments/DS5_Bridge,
 * derived from awalol/DS5Dongle). Uses the vendor-specific interface and its bulk
 * OUT pipe exactly like companion/native/AudioHelper/WinUsbBridgeTransport.cs and
 * host_bridge.cpp. Protocol constants and frame format are documented in
 * companion/src/shared/protocol.ts and companion/native/AudioHelper/Program.cs.
 */
object DualSenseBridgeCompanion {
    private const val REPORT_LENGTH = 64
    private const val REPORT_STATUS = 0x01
    private const val REPORT_COMMAND = 0x02
    private const val REPORT_ACK = 0x03
    private const val REPORT_AUDIO_STREAM = 0x07
    private const val AUDIO_FAST_FRAGMENT = 0x08
    private const val AUDIO_COMPACT_BYTES = 264
    private const val AUDIO_FRAGMENT_PAYLOAD = 57
    private const val AUDIO_FRAME_RATE = 3000f
    private const val FRAME_NANOS = 10_666_667L
    private const val VENDOR_GET_REPORT = 0x31
    private const val VENDOR_SET_REPORT = 0x32
    private const val CMD_SET_HAPTICS_GAIN = 0x01
    private const val CMD_SET_TRIGGER_EFFECT_INTENSITY = 0x0C
    private const val CMD_TEST_ADAPTIVE_TRIGGERS = 0x0D
    private const val CMD_RESET_ADAPTIVE_TRIGGERS = 0x0E
    private const val CMD_PREVIEW_ADAPTIVE_TRIGGER_EFFECT = 0x1F
    private const val CMD_APPLY_ADAPTIVE_TRIGGER_EFFECT = 0x20

    private val commandSequence = AtomicInteger(1)
    private val running = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "DualSenseBridgeCompanion").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
    }
    @Volatile private var lastResult = "Companion bridge transport not tested yet"
    @Volatile private var lastStatus = ""
    @Volatile private var framesWritten = 0L

    private data class Bridge(val device: UsbDevice, val intf: UsbInterface, val out: UsbEndpoint)

    @JvmStatic fun isRunning(): Boolean = running.get()
    @JvmStatic fun getLastResult(): String = lastResult

    /** Human-readable state for the wired controller diagnostics panel. */
    @JvmStatic fun getDiagnostics(): String =
        "Companion transport: ${if (running.get()) "running" else "idle"}; audio frames written=$framesWritten\n" +
            "Last companion result: $lastResult" +
            (if (lastStatus.isNotEmpty()) "\nCompanion status: $lastStatus" else "")

    /** Starts the default 180 Hz / 85% / 2.2 s full-band stereo test. */
    @JvmStatic fun startFullBandHapticTest(context: Context): Boolean {
        return startFullBandHapticTest(context, 180, 85, 2200L)
    }

    /**
     * Streams a locally generated stereo sine envelope to the bridge's vendor
     * bulk OUT endpoint. The bridge firmware forwards it to the physical
     * DualSense over its own Bluetooth link, including the real 3 kHz/frame
     * audio-haptics engine rather than the classic low/high motor emulation.
     */
    @JvmStatic fun startFullBandHapticTest(context: Context, frequencyHz: Int,
                                           amplitudePercent: Int, durationMs: Long): Boolean {
        if (!running.compareAndSet(false, true)) return false
        val frequency = frequencyHz.coerceIn(40, 400)
        val amplitude = amplitudePercent.coerceIn(5, 100)
        val duration = durationMs.coerceIn(250L, 10000L)
        lastResult = "Starting companion full-band haptics: ${frequency} Hz, ${amplitude}%, ${duration} ms..."
        val appContext = context.applicationContext
        executor.execute {
            try {
                lastResult = runHapticTest(appContext, duration, frequency, amplitude)
            } catch (e: Throwable) {
                lastResult = "Companion test failed: ${e.javaClass.simpleName}: ${e.message}"
                LimeLog.warning(lastResult)
            } finally {
                running.set(false)
            }
        }
        return true
    }

    /** Runs a 2.5 s custom trigger preview through companion command 0x1F. */
    @JvmStatic fun startCustomAdaptiveTriggerPreview(context: Context, mode: Int, target: Int,
                                                     startPercent: Int, wallPercent: Int,
                                                     forcePercent: Int): Boolean {
        return startCustomTriggerEffect(context, true, mode, target, startPercent, wallPercent, forcePercent)
    }

    /** Applies a persistent custom effect through companion command 0x20; reset cancels it. */
    @JvmStatic fun applyCustomAdaptiveTriggerEffect(context: Context, mode: Int, target: Int,
                                                    startPercent: Int, wallPercent: Int,
                                                    forcePercent: Int): Boolean {
        return startCustomTriggerEffect(context, false, mode, target, startPercent, wallPercent, forcePercent)
    }

    private fun startCustomTriggerEffect(context: Context, preview: Boolean, mode: Int, target: Int,
                                         startPercent: Int, wallPercent: Int, forcePercent: Int): Boolean {
        if (!running.compareAndSet(false, true)) return false
        val appContext = context.applicationContext
        val modeName = when (mode) { 1 -> "weapon"; 2 -> "vibration"; else -> "feedback" }
        val targetName = when (target) { 1 -> "L2"; 2 -> "R2"; else -> "both" }
        lastResult = "Starting companion custom trigger ${if (preview) "preview" else "apply"}..."
        executor.execute {
            try {
                lastResult = runCustomTriggerEffect(appContext, preview, mode, target,
                    startPercent, wallPercent, forcePercent, modeName, targetName)
            } catch (e: Throwable) {
                lastResult = "Custom trigger effect failed: ${e.javaClass.simpleName}: ${e.message}"
                LimeLog.warning(lastResult)
            } finally {
                running.set(false)
            }
        }
        return true
    }

    /** Runs one of the firmware's built-in feedback/weapon/vibration trigger tests. */
    @JvmStatic fun startAdaptiveTriggerTest(context: Context, mode: Int): Boolean {
        if (!running.compareAndSet(false, true)) return false
        val modeName = when (mode) {
            1 -> "weapon"
            2 -> "vibration"
            else -> "feedback"
        }
        lastResult = "Starting companion adaptive trigger test: $modeName..."
        val appContext = context.applicationContext
        executor.execute {
            try {
                lastResult = runTriggerTest(appContext, mode, modeName)
            } catch (e: Throwable) {
                lastResult = "Adaptive trigger test failed: ${e.javaClass.simpleName}: ${e.message}"
                LimeLog.warning(lastResult)
            } finally {
                running.set(false)
            }
        }
        return true
    }

    /** Clears both trigger test/persistent effects. */
    @JvmStatic fun resetAdaptiveTriggers(context: Context): Boolean {
        if (!running.compareAndSet(false, true)) return false
        lastResult = "Resetting companion adaptive triggers..."
        val appContext = context.applicationContext
        executor.execute {
            try {
                lastResult = runResetAdaptiveTriggers(appContext)
            } catch (e: Throwable) {
                lastResult = "Adaptive trigger reset failed: ${e.javaClass.simpleName}: ${e.message}"
                LimeLog.warning(lastResult)
            } finally {
                running.set(false)
            }
        }
        return true
    }

    private fun findBridge(context: Context): Pair<UsbManager, Bridge>? {
        val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return null
        for (device in manager.deviceList.values) {
            if (!DualSenseWiredOutput.isDirectDualSense(device.vendorId, device.productId)) continue
            for (index in 0 until device.interfaceCount) {
                val intf = device.getInterface(index)
                if (intf.interfaceClass != UsbConstants.USB_CLASS_VENDOR_SPEC) continue
                for (endpointIndex in 0 until intf.endpointCount) {
                    val out = intf.getEndpoint(endpointIndex)
                    if (out.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                        out.direction == UsbConstants.USB_DIR_OUT) {
                        return manager to Bridge(device, intf, out)
                    }
                }
            }
        }
        return null
    }

    private fun getReport(connection: UsbDeviceConnection, intf: UsbInterface, reportId: Int): ByteArray {
        val buffer = ByteArray(REPORT_LENGTH)
        val received = connection.controlTransfer(0xC1, VENDOR_GET_REPORT, reportId, intf.id,
            buffer, buffer.size, 400)
        if (received < REPORT_LENGTH) {
            throw IOException(String.format("companion GET_REPORT 0x%02x returned %d", reportId, received))
        }
        if ((buffer[0].toInt() and 0xff) != reportId) {
            throw IOException(String.format("companion GET_REPORT expected 0x%02x, got 0x%02x",
                reportId, buffer[0].toInt() and 0xff))
        }
        return buffer
    }

    private fun setReport(connection: UsbDeviceConnection, intf: UsbInterface, report: ByteArray) {
        if (report.size != REPORT_LENGTH) throw IOException("Companion report must be 64 bytes")
        val sent = connection.controlTransfer(0x41, VENDOR_SET_REPORT, report[0].toInt() and 0xff,
            intf.id, report, report.size, 400)
        if (sent < 0) throw IOException("companion SET_REPORT 0x02 failed: $sent")
    }

    private fun parseStatus(status: ByteArray): String {
        if ((status[0].toInt() and 0xff) != REPORT_STATUS) throw IOException("Unexpected status report")
        val major = status[5].toInt() and 0xff
        val minor = status[6].toInt() and 0xff
        val fwMajor = status[25].toInt() and 0xff
        val fwMinor = status[26].toInt() and 0xff
        val fwPatch = status[27].toInt() and 0xff
        val flags = status[20].toInt() and 0xff
        val gain = (status[13].toInt() and 0xff) or ((status[14].toInt() and 0xff) shl 8)
        return "protocol=$major.$minor firmware=$fwMajor.$fwMinor.$fwPatch " +
            "controllerConnected=${status[7].toInt() == 1} hapticsReady=${status[12].toInt() == 1} " +
            "hapticsGain=$gain% audioRecent=${status[11].toInt() == 1} " +
            "testBusy=${(flags and 0x01) != 0} adaptiveTriggersBusy=${(flags and 0x08) != 0} " +
            "adaptiveTriggerOutputRecent=${status[47].toInt() == 1}"
    }

    private fun waitForAck(connection: UsbDeviceConnection, intf: UsbInterface,
                           commandId: Int, sequence: Int): ByteArray {
        repeat(25) {
            Thread.sleep(8L)
            val ack = getReport(connection, intf, REPORT_ACK)
            val ackCommand = ack[7].toInt() and 0xff
            val ackSequence = ack[8].toInt() and 0xff
            if (ackCommand == commandId && ackSequence == sequence) {
                val result = ack[9].toInt() and 0xff
                if (result != 0) throw IOException("companion command 0x%02x rejected with ACK 0x%02x"
                    .format(commandId, result))
                return ack
            }
        }
        throw IOException("No companion ACK for command 0x%02x".format(commandId))
    }

    private fun sendCommand(connection: UsbDeviceConnection, intf: UsbInterface,
                            status: ByteArray, commandId: Int, value: Int,
                            extraPayload: ByteArray = ByteArray(0)): ByteArray {
        val sequence = commandSequence.getAndIncrement() and 0xff
        val report = ByteArray(REPORT_LENGTH)
        report[0] = REPORT_COMMAND.toByte()
        report[1] = 'D'.code.toByte()
        report[2] = 'S'.code.toByte()
        report[3] = '5'.code.toByte()
        report[4] = 'B'.code.toByte()
        // Use the protocol version reported by this firmware; newer command
        // builders advertise minor 25, which older bridges reject as bad version.
        report[5] = status[5]
        report[6] = status[6]
        report[7] = commandId.toByte()
        report[8] = sequence.toByte()
        report[9] = (value and 0xff).toByte()
        report[10] = ((value shr 8) and 0xff).toByte()
        for (i in extraPayload.indices) {
            if (11 + i >= REPORT_LENGTH) break
            report[11 + i] = extraPayload[i]
        }
        setReport(connection, intf, report)
        return waitForAck(connection, intf, commandId, sequence)
    }

    private fun writeHapticFrame(connection: UsbDeviceConnection, bridge: Bridge, sequence: Int,
                                 hapticEnvelope: ByteArray) {
        val compact = ByteArray(AUDIO_COMPACT_BYTES)
        System.arraycopy(hapticEnvelope, 0, compact, 0, min(hapticEnvelope.size, 64))
        val fragments = (AUDIO_COMPACT_BYTES + AUDIO_FRAGMENT_PAYLOAD - 1) / AUDIO_FRAGMENT_PAYLOAD
        for (fragment in 0 until fragments) {
            val report = ByteArray(REPORT_LENGTH)
            report[0] = REPORT_AUDIO_STREAM.toByte()
            report[1] = AUDIO_FAST_FRAGMENT.toByte()
            report[2] = (sequence and 0xff).toByte()
            report[3] = ((sequence shr 8) and 0xff).toByte()
            report[4] = fragment.toByte()
            report[5] = fragments.toByte()
            val offset = fragment * AUDIO_FRAGMENT_PAYLOAD
            val length = min(AUDIO_FRAGMENT_PAYLOAD, AUDIO_COMPACT_BYTES - offset)
            report[6] = length.toByte()
            System.arraycopy(compact, offset, report, 7, length)
            val sent = connection.bulkTransfer(bridge.out, report, report.size, 45)
            if (sent != report.size) {
                throw IOException("companion bulk OUT fragment $fragment returned $sent/${report.size}")
            }
        }
        framesWritten++
    }

    private fun runHapticTest(context: Context, durationMs: Long,
                              frequencyHz: Int, amplitudePercent: Int): String {
        val found = findBridge(context) ?: throw IOException("No DS5_Bridge companion vendor interface found")
        val manager = found.first
        val bridge = found.second
        if (!manager.hasPermission(bridge.device)) throw IOException("USB permission not granted")
        val connection = manager.openDevice(bridge.device) ?: throw IOException("Could not open USB device")
        var claimed = false
        try {
            claimed = connection.claimInterface(bridge.intf, true)
            if (!claimed) throw IOException("Could not claim companion interface ${bridge.intf.id}")
            val beforeReport = getReport(connection, bridge.intf, REPORT_STATUS)
            val before = parseStatus(beforeReport)
            lastStatus = before
            if (!before.contains("controllerConnected=true")) {
                throw IOException("Bridge reports controller not connected ($before)")
            }
            if (!before.contains("hapticsReady=true")) {
                throw IOException("Bridge reports haptics not ready ($before)")
            }
            sendCommand(connection, bridge.intf, beforeReport, CMD_SET_HAPTICS_GAIN, 100)
            val start = System.nanoTime()
            var nextDeadline = start
            val frameCount = ((durationMs * 1_000_000L) / FRAME_NANOS).toInt().coerceAtLeast(1)
            val amplitude = (amplitudePercent.coerceIn(5, 100) * 127 / 100).coerceAtLeast(1)
            val phaseStep = 2.0 * PI * frequencyHz / AUDIO_FRAME_RATE
            var phase = 0.0
            var sequence = 0
            var maxLateUs = 0L
            val envelope = ByteArray(64)
            for (frame in 0 until frameCount) {
                for (sample in 0 until 32) {
                    val value = (sin(phase) * amplitude).toInt().toByte()
                    envelope[sample * 2] = value
                    envelope[sample * 2 + 1] = value
                    phase += phaseStep
                    if (phase > 2.0 * PI) phase -= 2.0 * PI
                }
                writeHapticFrame(connection, bridge, sequence++, envelope)
                nextDeadline += FRAME_NANOS
                // Park most of the interval, yield for the final fraction, then
                // spin to an absolute deadline so reports never burst early or
                // accumulate whole-millisecond sleep rounding error.
                while (true) {
                    val remaining = nextDeadline - System.nanoTime()
                    if (remaining <= 0L) break
                    if (remaining > 2_000_000L) LockSupport.parkNanos(remaining - 1_000_000L)
                    else if (remaining > 250_000L) Thread.yield()
                }
                val lateUs = ((System.nanoTime() - nextDeadline).coerceAtLeast(0L)) / 1_000L
                if (lateUs > maxLateUs) maxLateUs = lateUs
            }
            // Two zero frames flush the firmware's two-frame haptic batch.
            repeat(4) { writeHapticFrame(connection, bridge, sequence++, ByteArray(64)) }
            Thread.sleep(30L)
            val after = parseStatus(getReport(connection, bridge.intf, REPORT_STATUS))
            lastStatus = after
            val elapsedMs = (System.nanoTime() - start) / 1_000_000L
            return "Companion full-band haptics OK: wrote $frameCount frames + 4 zero frames " +
                "in ${elapsedMs}ms (${frequencyHz} Hz stereo, amplitude ${amplitudePercent}%, gain 100%, " +
                "max scheduler lateness ${maxLateUs / 1000.0} ms). After: $after"
        } finally {
            if (claimed) {
                try { connection.releaseInterface(bridge.intf) } catch (_: Throwable) { }
            }
            connection.close()
        }
    }

    private fun runTriggerTest(context: Context, mode: Int, modeName: String): String {
        val found = findBridge(context) ?: throw IOException("No DS5_Bridge companion vendor interface found")
        val bridge = found.second
        if (!found.first.hasPermission(bridge.device)) throw IOException("USB permission not granted")
        val connection = found.first.openDevice(bridge.device) ?: throw IOException("Could not open USB device")
        var claimed = false
        try {
            claimed = connection.claimInterface(bridge.intf, true)
            if (!claimed) throw IOException("Could not claim companion interface ${bridge.intf.id}")
            val status = getReport(connection, bridge.intf, REPORT_STATUS)
            lastStatus = parseStatus(status)
            if (!lastStatus.contains("controllerConnected=true")) {
                throw IOException("Bridge reports controller not connected ($lastStatus)")
            }
            sendCommand(connection, bridge.intf, status, CMD_SET_TRIGGER_EFFECT_INTENSITY, 100)
            val value = (mode and 0xff) or (0 shl 8) // target 0 = both L2 and R2
            sendCommand(connection, bridge.intf, status, CMD_TEST_ADAPTIVE_TRIGGERS, value)
            Thread.sleep(120L)
            val after = parseStatus(getReport(connection, bridge.intf, REPORT_STATUS))
            lastStatus = after
            return "Companion adaptive trigger test started: $modeName (both triggers), " +
                "intensity 100%; firmware auto-clears after 2.5 s. After: $after"
        } finally {
            if (claimed) {
                try { connection.releaseInterface(bridge.intf) } catch (_: Throwable) { }
            }
            connection.close()
        }
    }

    private fun runCustomTriggerEffect(context: Context, preview: Boolean, mode: Int, target: Int,
                                       startPercent: Int, wallPercent: Int, forcePercent: Int,
                                       modeName: String, targetName: String): String {
        val found = findBridge(context) ?: throw IOException("No DS5_Bridge companion vendor interface found")
        val bridge = found.second
        if (!found.first.hasPermission(bridge.device)) throw IOException("USB permission not granted")
        val connection = found.first.openDevice(bridge.device) ?: throw IOException("Could not open USB device")
        var claimed = false
        try {
            claimed = connection.claimInterface(bridge.intf, true)
            if (!claimed) throw IOException("Could not claim companion interface ${bridge.intf.id}")
            val status = getReport(connection, bridge.intf, REPORT_STATUS)
            lastStatus = parseStatus(status)
            if (!lastStatus.contains("controllerConnected=true")) {
                throw IOException("Bridge reports controller not connected ($lastStatus)")
            }
            sendCommand(connection, bridge.intf, status, CMD_SET_TRIGGER_EFFECT_INTENSITY, 100)
            val value = (mode.coerceIn(0, 2)) or (target.coerceIn(0, 2) shl 8)
            val extra = byteArrayOf(startPercent.coerceIn(0, 100).toByte(),
                wallPercent.coerceIn(0, 100).toByte(), forcePercent.coerceIn(0, 100).toByte())
            val commandId = if (preview) CMD_PREVIEW_ADAPTIVE_TRIGGER_EFFECT else CMD_APPLY_ADAPTIVE_TRIGGER_EFFECT
            sendCommand(connection, bridge.intf, status, commandId, value, extra)
            Thread.sleep(120L)
            val after = parseStatus(getReport(connection, bridge.intf, REPORT_STATUS))
            lastStatus = after
            return "Companion custom trigger ${if (preview) "preview" else "apply"}: " +
                "$modeName target=$targetName start=${startPercent}% wall/frequency=${wallPercent}% " +
                "force=${forcePercent}%" +
                (if (preview) "; auto-clears after 2.5 s. " else "; persistent until reset/override. ") +
                "After: $after"
        } finally {
            if (claimed) {
                try { connection.releaseInterface(bridge.intf) } catch (_: Throwable) { }
            }
            connection.close()
        }
    }

    private fun runResetAdaptiveTriggers(context: Context): String {
        val found = findBridge(context) ?: throw IOException("No DS5_Bridge companion vendor interface found")
        val bridge = found.second
        if (!found.first.hasPermission(bridge.device)) throw IOException("USB permission not granted")
        val connection = found.first.openDevice(bridge.device) ?: throw IOException("Could not open USB device")
        var claimed = false
        try {
            claimed = connection.claimInterface(bridge.intf, true)
            if (!claimed) throw IOException("Could not claim companion interface ${bridge.intf.id}")
            val status = getReport(connection, bridge.intf, REPORT_STATUS)
            sendCommand(connection, bridge.intf, status, CMD_RESET_ADAPTIVE_TRIGGERS, 0)
            Thread.sleep(100L)
            val after = parseStatus(getReport(connection, bridge.intf, REPORT_STATUS))
            lastStatus = after
            return "Companion adaptive triggers reset (ACK OK). After: $after"
        } finally {
            if (claimed) {
                try { connection.releaseInterface(bridge.intf) } catch (_: Throwable) { }
            }
            connection.close()
        }
    }
}
