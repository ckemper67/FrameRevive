package com.framerevive.app

/**
 * Everything that happens between the front sensor chip, the button lights, the wave keys and the front buttons, in one
 * place and with no Android types, so every rule can be tested by feeding it events (see docs/sensor-lights-and-modes.md).
 *
 * The chip is in gesture mode (it reports waves) or proximity mode (it reports only whether a hand is near), as in Lenovo's
 * app. The phases, for a frame that is in use:
 *
 *   ACTIVE    gesture mode. Every wave acts at once. After [idleMs] without a wave or a button release: QUIET.
 *   SETTLING  gesture mode, [settleMs] after a hand woke the sensor. The hand is still travelling, to a button perhaps, so a
 *             wave in the direction of the buttons is held for [holdMs]: a front button going down in that time drops it,
 *             otherwise it acts late. Other waves act at once. After [settleMs]: ACTIVE.
 * A wave while a front button is down, or [afterButtonMs] after the last button event, is the hand leaving the button and is
 * ignored, in every phase.
 *
 *   QUIET     proximity mode. No waves arrive. A hand: SETTLING.
 *   SLEEPING  proximity mode, scheduled sleep. A hand is ignored. Waking: QUIET (nothing is switched).
 *
 * Besides the phase there is whether the screen is in use ([start] and [stop]). While it is not, nothing is timed and the lights
 * are left alone. A start is QUIET and dark; [stop] puts the chip back in gesture mode unless it is kept in proximity mode for sleep.
 *
 * The caller reports what happened and does what [Effects] asks. Timers go through [post] and [cancel].
 */
class FrontInput(
    private val chip: SensorChip,
    private val effects: Effects,
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val now: () -> Long,
    private val gestures: FrameGestures = FrameGestures(),
    private val idleMs: Long = 60_000,
    private val settleMs: Long = 3_000,
    private val holdMs: Long = FrameGestures.REACH_HOLD_MS,
    private val afterButtonMs: Long = FrameGestures.AFTER_BUTTON_MS,
) {
    interface Effects {
        /** The chip was switched; [result] is what the service said. Called whether or not the screen is in use. */
        fun chipSwitched(proximity: Boolean, reason: String, result: String)
        /** The lights should fade up (gesture mode) or down (proximity mode). Only called while the screen is in use. */
        fun lights(proximity: Boolean)
        /** Change the picture for this wave, now. The caller still decides whether the screen is ready for it. */
        fun wave(action: Int, keyCode: Int)
        /** Something for the log: a wave held back (`held`), or a held wave dropped (`ignored`). */
        fun note(type: String, fields: Map<String, Any?>)
    }

    enum class Phase { ACTIVE, SETTLING, QUIET, SLEEPING }

    var phase = Phase.ACTIVE
        private set
    /** True while the chip is in proximity mode. Kept across [stop] and [start] when asked, as the chip itself is. */
    val inProximity: Boolean get() = phase == Phase.QUIET || phase == Phase.SLEEPING
    private var inUse = false
    private var held: Runnable? = null
    private var lastButtonAt = Long.MIN_VALUE / 2
    private val idle = Runnable { if (!inProximity) toProximity(Phase.QUIET, "idle") }
    private val settled = Runnable { if (phase == Phase.SETTLING) phase = Phase.ACTIVE }

    /**
     * The screen is in use. The chip goes to proximity mode and the lights stay dark until a hand comes near, as after any quiet
     * spell (Lenovo's app starts lit, which leaves the buttons on for a minute with nobody there). If it is still in proximity
     * mode from sleep, nothing is switched.
     */
    fun start() {
        inUse = true
        if (!inProximity) toProximity(Phase.QUIET, "start")
    }

    /** The screen is not in use. Leaves the chip in gesture mode, which is how the system expects to find it, unless [keepProximity]. */
    fun stop(keepProximity: Boolean = false) {
        inUse = false
        cancel(idle); cancel(settled); dropHeld()
        if (!(keepProximity && inProximity)) toGesture(Phase.ACTIVE, "stop")
    }

    /** Scheduled sleep began: proximity mode, as Lenovo's app does. Safe to call while stopped. */
    fun sleep() {
        dropHeld()
        if (inProximity) phase = Phase.SLEEPING else toProximity(Phase.SLEEPING, "sleep")
    }

    /** The frame woke. Nothing is switched; the next hand brings the chip back to gesture mode. */
    fun wake() { if (phase == Phase.SLEEPING) phase = Phase.QUIET }

    /** The proximity sensor saw a hand. In proximity mode, and awake, that is the cue to go back to gesture mode. */
    fun hand() {
        if (!inUse || phase != Phase.QUIET) return
        toGesture(Phase.SETTLING, "hand")
        post(settled, settleMs)
    }

    /** A wave key was released. [accepting] is whether the screen is ready to act on it (gestures on, controls closed, and so on). */
    fun gestureKeyUp(keyCode: Int, rotation: Int, canceled: Boolean, accepting: Boolean) {
        if (keyCode in 289..292) activity()
        if (!accepting || canceled) return
        val sinceButton = now() - lastButtonAt
        if (sinceButton < afterButtonMs) {
            effects.note("ignored", mapOf("reason" to "hand leaving a button", "keyCode" to keyCode, "rotation" to rotation, "msSinceButton" to sinceButton))
            return
        }
        val action = gestures.accept(keyCode, rotation, now())
        if (action == 0) return
        if (keyCode == FrameGestures.REACH_KEY && phase == Phase.SETTLING) hold(action, keyCode, rotation)
        else effects.wave(action, keyCode)
    }

    /** A front button went down. A held wave was a hand reaching for it. */
    fun buttonDown(keyCode: Int, rotation: Int) {
        lastButtonAt = now()
        if (dropHeld()) effects.note("ignored", mapOf("reason" to "a button was pressed", "keyCode" to keyCode, "rotation" to rotation))
    }

    /** A front button was released. */
    fun buttonUp() { lastButtonAt = now(); activity() }

    /** Keeps the chip in gesture mode for another [idleMs]. Ignored in proximity mode. */
    private fun activity() {
        if (!inUse || inProximity) return
        cancel(idle); post(idle, idleMs)
    }

    private fun hold(action: Int, keyCode: Int, rotation: Int) {
        dropHeld()
        effects.note("held", mapOf("action" to if (action > 0) "next" else "previous", "keyCode" to keyCode, "rotation" to rotation, "ms" to holdMs))
        val r = Runnable { held = null; if (inUse && phase != Phase.SLEEPING) effects.wave(action, keyCode) }
        held = r
        post(r, holdMs)
    }

    /** Drops the waiting wave without a trace; true when there was one. */
    private fun dropHeld(): Boolean {
        val r = held ?: return false
        cancel(r); held = null
        return true
    }

    private fun toGesture(to: Phase, reason: String) {
        val result = chip.gestureOn()
        phase = to
        cancel(idle); cancel(settled)
        if (inUse) post(idle, idleMs)
        effects.chipSwitched(false, reason, result)
        if (inUse) effects.lights(false)
    }

    private fun toProximity(to: Phase, reason: String) {
        val result = chip.proximityOn()
        phase = to
        cancel(idle); cancel(settled); dropHeld()
        effects.chipSwitched(true, reason, result)
        if (inUse) effects.lights(true)
    }
}
