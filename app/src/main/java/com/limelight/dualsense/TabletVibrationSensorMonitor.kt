package com.limelight.dualsense

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.util.ArrayList
import kotlin.math.sqrt

/**
 * Uses the tablet's own accelerometer and gyroscope to measure nearby controller
 * vibration. This is a diagnostic aid: raw values depend on where the controller
 * rests relative to the tablet and on Android sensor aliasing/range.
 */
object TabletVibrationSensorMonitor {
    private val lock = Any()
    private var manager: SensorManager? = null
    private var listening = false
    private val accelMagnitude = ArrayList<Float>()
    private val gyroMagnitude = ArrayList<Float>()
    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val x = event.values[0].toDouble()
            val y = event.values[1].toDouble()
            val z = event.values[2].toDouble()
            val magnitude = sqrt(x * x + y * y + z * z).toFloat()
            synchronized(lock) {
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> if (accelMagnitude.size < 20000) accelMagnitude.add(magnitude)
                    Sensor.TYPE_GYROSCOPE -> if (gyroMagnitude.size < 20000) gyroMagnitude.add(magnitude)
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) { }
    }

    @JvmStatic fun start(context: Context, label: String = "haptics"): Boolean {
        val appContext = context.applicationContext
        val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
        synchronized(lock) {
            stopLocked()
            manager = sensorManager
            accelMagnitude.clear()
            gyroMagnitude.clear()
            val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            var registered = false
            // GAME rate needs no HIGH_SAMPLING_RATE_SENSORS permission; this remains
            // best-effort diagnostic instrumentation and must never crash the UI.
            if (accel != null) {
                registered = runCatching {
                    sensorManager.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
                }.getOrDefault(false) || registered
            }
            if (gyro != null) {
                registered = runCatching {
                    sensorManager.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
                }.getOrDefault(false) || registered
            }
            listening = registered
            return registered
        }
    }

    private fun stopLocked() {
        val activeManager = manager
        if (activeManager != null && listening) activeManager.unregisterListener(listener)
        listening = false
    }

    @JvmStatic fun stop(): String {
        synchronized(lock) { stopLocked() }
        return summarize()
    }

    /** Returns the current window summary and clears sample buffers while still listening. */
    @JvmStatic fun snapshotAndReset(): String {
        val summary = summarize()
        synchronized(lock) {
            accelMagnitude.clear()
            gyroMagnitude.clear()
        }
        return summary
    }

    @JvmStatic fun summarize(): String {
        val accel: FloatArray
        val gyro: FloatArray
        synchronized(lock) {
            accel = accelMagnitude.toFloatArray()
            gyro = gyroMagnitude.toFloatArray()
        }
        return "Tablet vibration sensors: accel=${format(accel, isAccel = true)}; " +
            "gyro=${format(gyro, isAccel = false)}"
    }

    private fun format(values: FloatArray, isAccel: Boolean): String {
        if (values.isEmpty()) return "no samples"
        var sum = 0.0
        for (v in values) sum += v
        val mean = sum / values.size
        var sq = 0.0
        var peakDeviation = 0.0
        var peak = 0.0
        for (v in values) {
            val d = v - mean
            sq += d * d
            if (kotlin.math.abs(d) > peakDeviation) peakDeviation = kotlin.math.abs(d)
            if (v > peak) peak = v.toDouble()
        }
        val std = sqrt(sq / values.size)
        val rms = sqrt(values.fold(0.0) { acc, v -> acc + v * v } / values.size)
        val unit = if (isAccel) "m/s²" else "rad/s"
        return if (isAccel) {
            "n=${values.size} mean=${fmt(mean)} std=${fmt(std)} peakDev=${fmt(peakDeviation)} $unit"
        } else {
            "n=${values.size} rms=${fmt(rms)} peak=${fmt(peak)} $unit"
        }
    }

    private fun fmt(value: Double): String = String.format(java.util.Locale.US, "%.4f", value)
}
