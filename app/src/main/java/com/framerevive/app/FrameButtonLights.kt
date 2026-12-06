package com.framerevive.app

import android.content.Context

/** The button lights, as Lenovo's "led" system service offers them. Each returns a short text for the log. */
interface LightChip {
    fun on(percent: Int): String
    fun off(): String
}

/** Calls the Lenovo "led" service by reflection. The lights are separate from the display backlight. */
class LedChip(context: Context) : LightChip {
    private val manager = runCatching { context.getSystemService("led") }.getOrNull()
    override fun on(percent: Int) = call("LedOn", percent)
    override fun off() = call("LedOff", null)
    private fun call(name: String, percent: Int?): String {
        val m = manager ?: return "no led service"
        return try {
            if (percent == null) m.javaClass.getMethod(name).invoke(m).toString()
            else m.javaClass.getMethod(name, Int::class.javaPrimitiveType).invoke(m, percent).toString()
        } catch (e: Exception) {
            android.util.Log.w("FrameReviveLights", "Button light control unavailable on this firmware")
            "${e.javaClass.simpleName}: ${e.message}"
        }
    }
}

/**
 * Fades the button lights the way Lenovo's app does: 5 percent every 100 ms, so about 2 seconds from dark to full or back.
 * [up] runs while the sensor is in gesture mode, [down] when it drops to proximity mode. A fade starts from the last level sent,
 * so a hand arriving part way through a fade-out turns round from there. The lights come on for a wave and go out when waves
 * stop counting; there is no timer of their own.
 */
class ButtonFade(
    private val chip: LightChip,
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val stepMs: Long = 100,
    private val step: Int = 5,
) {
    /** The last brightness sent, in percent. */
    var level = 0
        private set
    private var next = 0
    private val tickUp: Runnable = Runnable {
        send(next); next += step
        if (next <= 100) post(tickUp, stepMs)
    }
    private val tickDown: Runnable = Runnable {
        send(next); next -= step
        if (next > 0) post(tickDown, stepMs) else chip.off()
    }
    private fun send(percent: Int) { level = percent; chip.on(percent) }

    /** Full brightness at once (Lenovo's app does this at start), or dark when the chip is in proximity mode. */
    fun start(proximity: Boolean) { cancelFades(); if (proximity) chip.off() else send(100) }
    fun up() { cancelFades(); next = level; post(tickUp, stepMs) }
    fun down() { cancelFades(); next = level; post(tickDown, stepMs) }
    /** Dark at once and no fade left running. */
    fun stop() { cancelFades(); chip.off() }
    private fun cancelFades() { cancel(tickUp); cancel(tickDown) }
}
