package com.framerevive.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/** The two modes of the front sensor chip, as Lenovo's "tsensor" system service offers them. Each returns a short text for the log. */
interface SensorChip {
    fun gestureOn(): String
    fun proximityOn(): String
}

/** Calls the Lenovo "tsensor" service by reflection, as Lenovo's own app does. Needs no permission on the tested CD-3L501F. */
class TSensorChip(private val context: Context) : SensorChip {
    override fun gestureOn() = call("TSensorGSOn")
    override fun proximityOn() = call("TSensorPSOn")
    /** The method's result, or the reason it could not run (a SecurityException would mean this app is not allowed). */
    private fun call(name: String): String {
        val service = runCatching { context.getSystemService("tsensor") }.getOrNull() ?: return "no tsensor service"
        return try {
            service.javaClass.getMethod(name).invoke(service).toString()
        } catch (e: java.lang.reflect.InvocationTargetException) {
            "${e.targetException?.javaClass?.simpleName}: ${e.targetException?.message}"
        } catch (e: Exception) {
            "${e.javaClass.simpleName}: ${e.message}"
        }
    }
}

/** Reports hands near the frame from the Android proximity sensor, which only produces readings while the chip is in proximity mode. */
class ProximityHand(context: Context, private val onReading: (value: Float, atMs: Long, lateMs: Long) -> Unit) : SensorEventListener {
    companion object {
        /**
         * Whether a proximity reading means a hand is near. On the CD-3L501F the chip reports 0 for nothing there and 1 for a
         * hand (the opposite of most phones), the same reading Lenovo's app acts on.
         */
        fun handPresent(value: Float) = value > 0f
    }
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    fun start() { proximity?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
    fun stop() = sensors.unregisterListener(this)
    override fun onSensorChanged(event: SensorEvent) {
        if (event.values.isEmpty()) return
        // The time the sensor took the reading, so a busy moment on the slow frame does not stretch or squash a short hand. Where the
        // sensor's clock is not the elapsed-realtime clock, use the time it reached us.
        val received = android.os.SystemClock.elapsedRealtime()
        val taken = event.timestamp / 1_000_000
        val usable = kotlin.math.abs(received - taken) < 2_000
        onReading(event.values[0], if (usable) taken else received, if (usable) (received - taken).coerceAtLeast(0) else 0L)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
