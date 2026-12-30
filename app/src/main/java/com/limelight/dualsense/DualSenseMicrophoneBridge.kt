package com.limelight.dualsense

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.limelight.Game
import com.limelight.LimeLog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ArrayBlockingQueue
import com.limelight.dualsense.usb.DualSenseWiredOutput

/**
 * Captures either the Android device microphone or the USB DualSense audio input,
 * encodes 20 ms Opus frames, and forwards them to Apollo Extended. The controller
 * mute button gates forwarding only; it never changes the physical microphone route.
 */
object DualSenseMicrophoneBridge {
    const val SOURCE_OFF = "off"
    const val SOURCE_DEVICE = "device"
    const val SOURCE_DUALSENSE = "dualsense"
    private const val FAIL_CLOSED_ID = "microphone"
    private const val FAIL_CLOSED_TITLE = "DualSense microphone capture"

    @Volatile private var selectedSource = SOURCE_OFF
    @Volatile private var recoveryContext: Context? = null
    @Volatile private var muted = false
    @Volatile private var hardwareMuted = false
    @Volatile private var running = false
    private val stopRequested = AtomicBoolean(false)
    private val workerGeneration = AtomicLong(0L)
    private val nativeLock = Any()
    private const val CAPTURE_NONE = 0
    private const val CAPTURE_BLUETOOTH_HCI = 1
    private const val CAPTURE_BLUETOOTH_DIRECT = 2
    private const val CAPTURE_RECORDER = 3
    @Volatile private var captureRoute = CAPTURE_NONE
    private var captureThread: Thread? = null
    private var bluetoothDecodeThread: Thread? = null
    private var recorder: AudioRecord? = null
    // The adapter's ACL reader is also responsible for gamepad input. Never do
    // Opus decode or network transmission inline on that real-time USB thread.
    private val bluetoothFrameQueue = ArrayBlockingQueue<ByteArray>(24)
    private var bluetoothFramesDropped = 0L
    private val bluetoothFramesReceived = AtomicLong(0)
    private val bluetoothStreamFramesSent = AtomicLong(0)
    private val bluetoothStreamFailures = AtomicLong(0)
    @Volatile private var bluetoothCaptureStartedAtMs = 0L
    @Volatile private var lastBluetoothFrameAtMs = 0L
    @Volatile private var lastBluetoothStreamSendAtMs = 0L

    @JvmStatic @Synchronized fun configure(source: String?) {
        val normalized = when (source) {
            SOURCE_DEVICE, SOURCE_DUALSENSE -> source
            else -> SOURCE_OFF
        }
        if (normalized != selectedSource) {
            // Tear down the old route while its source is still selected so
            // Bluetooth capture cannot remain armed after switching to device/off.
            stop()
            selectedSource = normalized
        }
    }

    @JvmStatic fun selectedSource(): String = selectedSource
    private fun forwardingMuted(): Boolean = muted || hardwareMuted
    @JvmStatic fun isMuted(): Boolean = forwardingMuted()
    @JvmStatic fun isRunning(): Boolean = running
    @JvmStatic fun isDirectBluetoothCaptureActive(): Boolean =
        running && captureRoute == CAPTURE_BLUETOOTH_DIRECT && selectedSource == SOURCE_DUALSENSE

    @JvmStatic fun registerRecovery() {
        FailClosedCenter.registerRetry(FAIL_CLOSED_ID) { context ->
            val game = Game.instance
            game != null && game.connected && start(context)
        }
    }

    /** Record a fail-closed start refusal and return false for concise call sites. */
    private fun failClosed(reason: String): Boolean {
        LimeLog.warning("DualSense microphone: $reason")
        recoveryContext?.let {
            FailClosedCenter.recordFailure(it, FAIL_CLOSED_ID, FAIL_CLOSED_TITLE, reason)
        }
        return false
    }

    @JvmStatic fun stopIfUsingDualSense() {
        if (selectedSource == SOURCE_DUALSENSE) stop()
    }

    @JvmStatic fun setMuted(value: Boolean): Boolean {
        synchronized(nativeLock) {
            if (muted == value) return forwardingMuted()
            muted = value
            // Clear queued BT frames and the native half-frame at the same
            // boundary so pre-mute audio cannot be sent after unmuting.
            bluetoothFrameQueue.clear()
            val reset = runCatching { DualSenseMicrophoneNative.resetBufferedAudio() }
            if (!value && reset.isFailure) {
                muted = true
                failClosed("Refusing unmute: microphone codec reset failed")
                return true
            }
            DualSenseWiredOutput.setMicrophoneMuted(value)
            DualSenseBridge.setMicrophoneMuted(value)
            DirectDualSenseBt.setMicrophoneMuted(value)
            LimeLog.info("DualSense microphone forwarding " + if (value) "muted" else "unmuted")
            return forwardingMuted()
        }
    }

    @JvmStatic fun toggleMuted(): Boolean = setMuted(!muted)

    /** Hardware mute is an additional observed gate; it can never clear software mute. */
    @JvmStatic fun observeHardwareMute(observed: Boolean) {
        if (!isDirectBluetoothCaptureActive() || hardwareMuted == observed) return
        synchronized(nativeLock) {
            if (!isDirectBluetoothCaptureActive() || hardwareMuted == observed) return
            hardwareMuted = observed
            if (observed) {
                bluetoothFrameQueue.clear()
                runCatching { DualSenseMicrophoneNative.resetBufferedAudio() }
            }
            LimeLog.info("DualSense hardware microphone mute observed=$observed; software mute=$muted")
        }
    }

    @JvmStatic @Synchronized fun start(context: Context): Boolean {
        recoveryContext = context.applicationContext
        stop()
        hardwareMuted = false
        val generation = workerGeneration.incrementAndGet()
        if (selectedSource == SOURCE_OFF) {
            return false
        }
        if (!DualSenseMicrophoneNative.start()) {
            return failClosed("Microphone Opus encoder failed to start")
        }

        // Privacy fail-closed: a fresh stream never forwards microphone audio
        // until the user explicitly unmutes (the DualSense mute button toggles).
        setMuted(true)

        // The USB bridge is a raw Bluetooth HCI transport, not an Android
        // AudioDevice. Its DualSense microphone returns Opus frames inside BT
        // HID input reports and is decoded by onBluetoothOpusFrame() below.
        if (selectedSource == SOURCE_DUALSENSE && DualSenseBridge.controllerConnected) {
            if (!DualSenseMicrophoneNative.startBluetooth()) {
                DualSenseMicrophoneNative.stop()
                return failClosed("Bluetooth microphone codec failed to start for the HCI bridge")
            }
            if (!DualSenseBridge.setBluetoothMicrophoneCapture(true)) {
                DualSenseMicrophoneNative.stop()
                return failClosed("HCI bridge refused microphone capture enablement")
            }
            DualSenseBridge.setMicrophoneMuted(muted)
            DualSenseWiredOutput.setMicrophoneMuted(muted)
            bluetoothFrameQueue.clear()
            bluetoothFramesDropped = 0
            bluetoothFramesReceived.set(0)
            bluetoothStreamFramesSent.set(0)
            bluetoothStreamFailures.set(0)
            bluetoothCaptureStartedAtMs = android.os.SystemClock.elapsedRealtime()
            lastBluetoothFrameAtMs = 0L
            lastBluetoothStreamSendAtMs = 0L
            stopRequested.set(false)
            captureRoute = CAPTURE_BLUETOOTH_HCI
            running = true
            bluetoothDecodeThread = Thread({ bluetoothDecodeLoop(generation) },
                "DualSenseBluetoothMicrophone").apply {
                isDaemon = true
                start()
            }
            FailClosedCenter.recordSuccess(context, FAIL_CLOSED_ID)
            LimeLog.info("DualSense Bridge microphone capture armed")
            return true
        }

        if (selectedSource == SOURCE_DUALSENSE && DirectDualSenseBt.isDirectHidConnected(context)) {
            if (!DualSenseMicrophoneNative.startBluetooth()) {
                DualSenseMicrophoneNative.stop()
                return failClosed("Bluetooth microphone codec failed to start for direct Bluetooth")
            }
            bluetoothFrameQueue.clear()
            bluetoothFramesDropped = 0
            bluetoothFramesReceived.set(0)
            bluetoothStreamFramesSent.set(0)
            bluetoothStreamFailures.set(0)
            bluetoothCaptureStartedAtMs = android.os.SystemClock.elapsedRealtime()
            lastBluetoothFrameAtMs = 0L
            lastBluetoothStreamSendAtMs = 0L
            stopRequested.set(false)
            captureRoute = CAPTURE_BLUETOOTH_DIRECT
            running = true
            bluetoothDecodeThread = Thread({ bluetoothDecodeLoop(generation) },
                "DirectDualSenseBluetoothMicrophone").apply {
                isDaemon = true
                start()
            }
            if (!DirectDualSenseBt.setBluetoothMicrophoneCapture(true)) {
                running = false
                captureRoute = CAPTURE_NONE
                bluetoothDecodeThread?.interrupt()
                bluetoothDecodeThread = null
                DualSenseMicrophoneNative.stop()
                return failClosed("Direct Bluetooth controller refused microphone capture enablement")
            }
            FailClosedCenter.recordSuccess(context, FAIL_CLOSED_ID)
            LimeLog.info("Direct DualSense Bluetooth microphone capture armed")
            return true
        }

        if (selectedSource == SOURCE_DUALSENSE && Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            DualSenseMicrophoneNative.stop()
            return failClosed("DualSense USB microphone route verification requires Android 7 or newer")
        }

        val minBuffer = AudioRecord.getMinBufferSize(48_000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            DualSenseMicrophoneNative.stop()
            return failClosed("Unsupported 48 kHz mono capture on this device")
        }
        val bufferSize = maxOf(minBuffer * 2, 960 * 2 * 4)
        val audioRecord = createRecorder(bufferSize) ?: run {
            DualSenseMicrophoneNative.stop()
            return false
        }

        var selectedDualSenseMic: AudioDeviceInfo? = null
        if (selectedSource == SOURCE_DUALSENSE) {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val candidates = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
                isConfirmedDualSenseUsbMic(it)
            }
            if (candidates.size != 1) {
                audioRecord.release()
                DualSenseMicrophoneNative.stop()
                return failClosed(if (candidates.isEmpty())
                    "Confirmed DualSense USB microphone endpoint not found"
                else "Ambiguous USB microphone endpoints; refusing to guess the DualSense microphone")
            }
            val controllerMic = candidates[0]
            selectedDualSenseMic = controllerMic
            if (!audioRecord.setPreferredDevice(controllerMic)) {
                audioRecord.release()
                DualSenseMicrophoneNative.stop()
                return failClosed("Android refused the confirmed DualSense microphone route")
            }
        }

        try {
            audioRecord.startRecording()
        } catch (error: Throwable) {
            audioRecord.release()
            DualSenseMicrophoneNative.stop()
            return failClosed("Microphone capture start failed: ${error.message}")
        }
        if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            audioRecord.release()
            DualSenseMicrophoneNative.stop()
            return failClosed("Microphone capture did not enter recording state")
        }
        if (selectedSource == SOURCE_DUALSENSE) {
            val routed = audioRecord.routedDevice
            if (routed == null || !isConfirmedDualSenseUsbMic(routed) ||
                selectedDualSenseMic == null || routed.id != selectedDualSenseMic.id) {
                try { audioRecord.stop() } catch (_: Throwable) { }
                audioRecord.release()
                DualSenseMicrophoneNative.stop()
                return failClosed("Refused capture: active microphone route is not the confirmed DualSense USB microphone")
            }
        }

        recorder = audioRecord
        stopRequested.set(false)
        captureRoute = CAPTURE_RECORDER
        running = true
        captureThread = Thread({ captureLoop(audioRecord, generation) }, "DualSenseMicrophone").apply {
            isDaemon = true
            start()
        }
        DualSenseWiredOutput.setMicrophoneMuted(muted)
        DirectDualSenseBt.setMicrophoneMuted(muted)
        FailClosedCenter.recordSuccess(context, FAIL_CLOSED_ID)
        LimeLog.info("Client microphone capture started: $selectedSource")
        return true
    }

    /** Called only for filtered BT Duplex 0xD4 Opus frames. */
    @JvmStatic fun onBluetoothOpusFrame(opus: ByteArray) {
        if (!running || selectedSource != SOURCE_DUALSENSE || forwardingMuted() || opus.isEmpty()) return
        bluetoothFramesReceived.incrementAndGet()
        lastBluetoothFrameAtMs = android.os.SystemClock.elapsedRealtime()
        // Keep the newest audio when a transient network stall occurs. This is
        // preferable to blocking the ACL reader and losing many later HID/mic
        // packets at the USB boundary.
        if (!bluetoothFrameQueue.offer(opus)) {
            bluetoothFrameQueue.poll()
            if (!bluetoothFrameQueue.offer(opus)) return
            bluetoothFramesDropped++
            if (bluetoothFramesDropped == 1L || bluetoothFramesDropped % 50L == 0L) {
                LimeLog.warning("DualSense BT microphone queue overrun: $bluetoothFramesDropped frame(s) dropped")
            }
        }
    }

    private fun bluetoothDecodeLoop(generation: Long) {
        try {
            while (!stopRequested.get() && running && selectedSource == SOURCE_DUALSENSE &&
                workerGeneration.get() == generation) {
                val opus = bluetoothFrameQueue.take()
                // The Bluetooth DualSense microphone uses its own 10 ms Opus
                // framing. Decode it locally, then feed the normal 48 kHz/20 ms
                // Moonlight microphone encoder so the host sees precisely the
                // same stream format as an Android-device microphone capture.
                // This intentionally keeps the controller-radio cadence out of
                // the encrypted host microphone transport.
                synchronized(nativeLock) {
                    if (!forwardingMuted() && workerGeneration.get() == generation) {
                        val result = DualSenseMicrophoneNative.decodeBluetoothAndSend(opus)
                        if (workerGeneration.get() == generation) {
                            // A successful result of 0 represents one complete 20 ms
                            // Moonlight packet; 1 means the first 10 ms BT half was
                            // buffered locally and is expected.
                            if (result == 0) {
                                bluetoothStreamFramesSent.incrementAndGet()
                                lastBluetoothStreamSendAtMs = android.os.SystemClock.elapsedRealtime()
                            } else if (result < 0) {
                                bluetoothStreamFailures.incrementAndGet()
                            }
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Normal shutdown.
        } catch (error: Throwable) {
            if (workerGeneration.get() == generation) {
                running = false
                failClosed("Bluetooth microphone worker stopped: ${error.message}")
            }
        } finally {
            // A timed-out worker from a previous generation must never clear a
            // freshly started stream's running flag.
            if (workerGeneration.get() == generation) running = false
        }
    }

    private fun isConfirmedDualSenseUsbMic(info: AudioDeviceInfo): Boolean {
        if (info.type != AudioDeviceInfo.TYPE_USB_DEVICE &&
            info.type != AudioDeviceInfo.TYPE_USB_HEADSET) return false
        val product = info.productName?.toString()?.lowercase() ?: return false
        return product.contains("dualsense") || product.contains("wireless controller")
    }

    private fun createRecorder(bufferSize: Int): AudioRecord? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48_000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build())
                .setBufferSizeInBytes(bufferSize)
                .build()
        } else {
            @Suppress("DEPRECATION")
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 48_000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
        }
    } catch (_: SecurityException) {
        // RECORD_AUDIO can be revoked between the start check and recorder construction.
        failClosed("Microphone permission unavailable or revoked")
        null
    } catch (error: Throwable) {
        failClosed("Microphone recorder creation failed: ${error.message}")
        null
    }

    private fun captureLoop(audioRecord: AudioRecord, generation: Long) {
        val frame = ShortArray(960)
        var firstPacket = true
        try {
            while (!stopRequested.get() && workerGeneration.get() == generation) {
                val read = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioRecord.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                } else {
                    @Suppress("DEPRECATION") audioRecord.read(frame, 0, frame.size)
                }
                if (read != frame.size) {
                    // READ_BLOCKING at 48 kHz normally fills the full 20 ms
                    // frame. A negative/short result must not become a silent
                    // busy loop or be mistaken for valid audio.
                    if (!stopRequested.get() && workerGeneration.get() == generation) {
                        failClosed("Microphone capture read failed: $read/${frame.size}")
                    }
                    break
                }
                synchronized(nativeLock) {
                    if (!forwardingMuted() && workerGeneration.get() == generation) {
                        val result = DualSenseMicrophoneNative.encodeAndSend(frame)
                        if (result == 0 && firstPacket) {
                            firstPacket = false
                            LimeLog.info("Client microphone first packet forwarded")
                        }
                    }
                }
            }
        } catch (error: Throwable) {
            if (workerGeneration.get() == generation) {
                failClosed("Microphone capture stopped unexpectedly: ${error.message}")
            }
        } finally {
            if (workerGeneration.get() == generation) running = false
        }
    }

    @JvmStatic @Synchronized fun stop() {
        workerGeneration.incrementAndGet()
        // Always disarm both Bluetooth routes regardless of the currently
        // selected source; a failed source switch must never leave one armed.
        DualSenseBridge.setBluetoothMicrophoneCapture(false)
        DirectDualSenseBt.setBluetoothMicrophoneCapture(false)
        stopRequested.set(true)
        bluetoothDecodeThread?.interrupt()
        bluetoothDecodeThread?.join(300)
        bluetoothDecodeThread = null
        bluetoothFrameQueue.clear()
        try { recorder?.stop() } catch (_: Throwable) { }
        captureThread?.join(300)
        captureThread = null
        try { recorder?.release() } catch (_: Throwable) { }
        recorder = null
        captureRoute = CAPTURE_NONE
        running = false
        hardwareMuted = false
        synchronized(nativeLock) { DualSenseMicrophoneNative.stop() }
        DualSenseBridge.setMicrophoneMuted(muted)
        DirectDualSenseBt.setMicrophoneMuted(muted)
    }

    /** Compact, live end-to-end client-side status for the in-stream bridge popup. */
    @JvmStatic @Synchronized fun diagnostics(): String {
        if (!running) return "inactive"
        if (selectedSource != SOURCE_DUALSENSE) return "phone / USB capture active"
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = (now - bluetoothCaptureStartedAtMs).coerceAtLeast(0L)
        val received = bluetoothFramesReceived.get()
        // DualSense Bluetooth microphone packets represent 10 ms each. This
        // is intentionally an estimate: it exposes sustained loss while not
        // pretending the Android-side queue is host acknowledgement.
        val expected = elapsed / 10L
        val estimatedMissing = (expected - received).coerceAtLeast(0L)
        val inputAge = if (lastBluetoothFrameAtMs == 0L) -1L else now - lastBluetoothFrameAtMs
        val sendAge = if (lastBluetoothStreamSendAtMs == 0L) -1L else now - lastBluetoothStreamSendAtMs
        return "BT mic: rx $received/$expected · est. missing $estimatedMissing\n" +
            "queue ${bluetoothFrameQueue.size}/24 · queue drops $bluetoothFramesDropped\n" +
            "stream: ${bluetoothStreamFramesSent.get()} × 20 ms sent · " +
            "failures ${bluetoothStreamFailures.get()}\n" +
            "BT age ${if (inputAge < 0) "n/a" else "${inputAge}ms"} · " +
            "stream age ${if (sendAge < 0) "n/a" else "${sendAge}ms"}"
    }
}
