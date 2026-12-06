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

/**
 * Switches the front sensor chip the way Lenovo's original app does (see docs/sensor-lights-and-modes.md).
 *
 * - In gesture mode the chip reports waves as key events and nothing else. After [idleMs] without a gesture or a button key
 *   press it drops to proximity mode, where it only reports whether a hand is near.
 * - The first hand to come near, unless the frame is asleep, switches it back to gesture mode. That approach produces no wave,
 *   so reaching for a button after a quiet spell cannot change the photo.
 * - Going to sleep switches to proximity mode. Waking does not switch anything: the chip stays in proximity mode until a hand
 *   comes near.
 * - [onMode] is told each time the mode changes while running (the button lights fade up for gesture mode and down for
 *   proximity mode).
 *
 * Lenovo's app uses 60 seconds. [stop] restores gesture mode unless asked to keep proximity mode, so the chip is not left in
 * proximity mode while nothing here is watching it.
 */
class FrameSensorMode(
    private val chip: SensorChip,
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val idleMs: Long = 60_000,
    private val log: (String, String) -> Unit = { _, _ -> },
    private val onMode: (proximity: Boolean) -> Unit = {},
    private val now: () -> Long = { 0L },
    private val settleMs: Long = 3_000,
) {
    private var running = false
    private var settleUntil = Long.MIN_VALUE
    private var sleeping = false
    /** True while the chip is in proximity mode. Kept across [stop] and [start] when asked, as the chip itself is. */
    var proximity = false
        private set
    private val idle = Runnable { switch(toProximity = true, reason = "idle") }

    /** Starts watching. The chip goes to gesture mode, unless it is still in proximity mode from sleep. */
    fun start() {
        running = true
        if (!proximity) switch(toProximity = false, reason = "start")
    }

    /** Stops watching. Leaves the chip in gesture mode, which is how the system expects to find it, unless [keepProximity]. */
    fun stop(keepProximity: Boolean = false) {
        running = false; cancel(idle)
        if (!(keepProximity && proximity)) switch(toProximity = false, reason = "stop")
    }

    /** A gesture or a button key release: keeps the chip in gesture mode for another [idleMs]. Ignored in proximity mode. */
    fun activity() {
        if (!running || proximity) return
        cancel(idle); post(idle, idleMs)
    }

    /** The proximity sensor saw a hand. In proximity mode, and awake, that is the cue to go back to gesture mode. */
    fun handNear() {
        if (!running || !proximity || sleeping) return
        switch(toProximity = false, reason = "hand")
        settleUntil = now() + settleMs
    }

    /**
     * True for [settleMs] after a hand woke the sensor. The hand that did it is still on its way, to a button perhaps, and
     * its next movement would read as a wave: Lenovo's app has this gap, and a Star press lands on the picture the wave
     * has just replaced. A wave in the direction of the buttons is held back in this time (see [WaveHold]).
     */
    fun settling(): Boolean = running && now() < settleUntil

    /** The frame went to sleep (scheduled sleep): proximity mode, as Lenovo's app does. Safe to call while stopped. */
    fun sleep() {
        sleeping = true
        if (!proximity) switch(toProximity = true, reason = "sleep")
    }

    /** The frame woke. Nothing is switched; the next hand brings the chip back to gesture mode. */
    fun wake() { sleeping = false }

    private fun switch(toProximity: Boolean, reason: String) {
        val result = if (toProximity) chip.proximityOn() else chip.gestureOn()
        proximity = toProximity
        cancel(idle)
        if (running && !toProximity) post(idle, idleMs)
        log(if (toProximity) "proximity" else "gesture", "$reason: $result")
        if (running) onMode(toProximity)
    }

    companion object {
        /**
         * Whether a proximity reading means a hand is near. On the CD-3L501F the chip reports 0 for nothing there and 1 for a
         * hand (the opposite of most phones), the same reading Lenovo's app acts on.
         */
        fun handPresent(value: Float) = value > 0f
    }
}

/** Reports hands near the frame from the Android proximity sensor, which only produces readings while the chip is in proximity mode. */
class ProximityHand(context: Context, private val onHand: () -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    fun start() { proximity?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
    fun stop() = sensors.unregisterListener(this)
    override fun onSensorChanged(event: SensorEvent) {
        if (event.values.isNotEmpty() && FrameSensorMode.handPresent(event.values[0])) onHand()
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
