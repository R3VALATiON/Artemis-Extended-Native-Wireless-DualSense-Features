package com.limelight.dualsense

import android.content.Context
import android.os.SystemClock
import com.limelight.LimeLog
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.sin

/**
 * Software-only full-band haptics test for a DualSense paired directly with Android.
 * Feeds the existing DirectDualSenseBt native-audio queue; this replaces the Pico
 * bridge's audio-haptics function with local Android software and requires no USB.
 */
object DirectDualSenseBtLocalHaptics {
    private const val FRAME_NANOS = 10_666_667L
    private const val SAMPLE_RATE = 3000.0
    private const val FRAME_BYTES = 64
    private val running = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "DirectDualSenseBtLocalHaptics").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
    }
    @Volatile private var lastResult = "Direct Bluetooth local haptics not tested yet"
    @Volatile private var framesWritten = 0L

    @JvmStatic fun isRunning(): Boolean = running.get()
    @JvmStatic fun getLastResult(): String = lastResult
    @JvmStatic fun getDiagnostics(): String =
        "Direct Bluetooth local haptics: ${if (running.get()) "running" else "idle"}; frames=$framesWritten\n" +
            "Last direct Bluetooth haptics result: $lastResult"

    @JvmStatic fun startFullBandTest(context: Context, frequencyHz: Int,
                                     amplitudePercent: Int, durationMs: Long): Boolean {
        if (!running.compareAndSet(false, true)) return false
        val appContext = context.applicationContext
        val frequency = frequencyHz.coerceIn(40, 400)
        val amplitude = amplitudePercent.coerceIn(5, 100)
        val duration = durationMs.coerceIn(250L, 10000L)
        lastResult = "Starting direct Bluetooth full-band haptics: $frequency Hz, $amplitude%, $duration ms..."
        executor.execute {
            try {
                lastResult = runTest(appContext, frequency, amplitude, duration)
            } catch (e: Throwable) {
                lastResult = "Direct Bluetooth haptics failed: ${e.javaClass.simpleName}: ${e.message}"
                LimeLog.warning(lastResult)
            } finally {
                running.set(false)
            }
        }
        return true
    }

    private fun waitUntil(deadline: Long) {
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) return
            if (remaining > 2_000_000L) LockSupport.parkNanos(remaining - 1_000_000L)
            else if (remaining > 250_000L) Thread.yield()
        }
    }

    private fun runTest(context: Context, frequencyHz: Int, amplitudePercent: Int,
                        durationMs: Long): String {
        if (!DirectDualSenseBt.isDirectHidConnected(context)) {
            throw IOException("No DualSense directly paired with Android Bluetooth HID")
        }
        val frameCount = ((durationMs * 1_000_000L) / FRAME_NANOS).toInt().coerceAtLeast(1)
        val amplitude = (amplitudePercent * 127 / 100).coerceAtLeast(1)
        val phaseStep = 2.0 * PI * frequencyHz / SAMPLE_RATE
        var phase = 0.0
        var maxLateUs = 0L
        val envelope = ByteArray(FRAME_BYTES)
        val start = System.nanoTime()
        var nextDeadline = start
        for (frame in 0 until frameCount) {
            for (sample in 0 until 32) {
                val value = (sin(phase) * amplitude).toInt().toByte()
                envelope[sample * 2] = value
                envelope[sample * 2 + 1] = value
                phase += phaseStep
                if (phase > 2.0 * PI) phase -= 2.0 * PI
            }
            if (!DirectDualSenseBt.sendLocalHaptics(context, envelope)) {
                throw IOException("DirectDualSenseBt rejected local haptics frame $frame")
            }
            framesWritten++
            nextDeadline += FRAME_NANOS
            waitUntil(nextDeadline)
            val lateUs = ((System.nanoTime() - nextDeadline).coerceAtLeast(0L)) / 1_000L
            if (lateUs > maxLateUs) maxLateUs = lateUs
        }
        // Flush the existing four-frame prebuffer and the bt audio owner's queue.
        repeat(6) {
            if (!DirectDualSenseBt.sendLocalHaptics(context, ByteArray(FRAME_BYTES))) {
                throw IOException("DirectDualSenseBt rejected local haptics flush frame")
            }
            framesWritten++
            nextDeadline += FRAME_NANOS
            waitUntil(nextDeadline)
        }
        val activeBeforeStop = DirectDualSenseBt.isNativeAudioActive()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        // Let the last queued silence slots drain, then release the native-audio owner
        // cleanly so the controller returns to ordinary state-report output.
        Thread.sleep(90L)
        DirectDualSenseBt.stopNativeAudio(context)
        return "Direct Bluetooth full-band haptics OK: $frameCount sound frames + 6 zero frames " +
            "in ${elapsedMs}ms (${frequencyHz} Hz stereo, amplitude ${amplitudePercent}%, " +
            "max scheduler lateness ${maxLateUs / 1000.0} ms, nativeAudioWasActive=$activeBeforeStop)"
    }
}
