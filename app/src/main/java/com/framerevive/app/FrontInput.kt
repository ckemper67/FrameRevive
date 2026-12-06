package com.framerevive.app

/** Why a wave key release did not change the picture, or why a held wave was dropped. */
enum class Reason {
    CANCELED, NOT_IN_USE, ASLEEP,
    /** Gestures are off, the controls are open, or the screen is not ready; the detail says which. */
    SCREEN_BLOCKED,
    /** The key has no meaning in this display rotation (an up or down wave in portrait, for instance). */
    NO_ACTION,
    /** A front button is down, or was a moment ago: the hand is leaving it. */
    BUTTON_QUIET,
    COOLDOWN,
    /** A held wave was dropped because a front button went down: the hand was reaching for it. */
    BUTTON_PRESSED,
    /** A held wave was dropped because the screen stopped being in use, the frame went to sleep, or the sensor went quiet. */
    STOPPED, SLEPT, WENT_QUIET,
}

/** What became of one wave key release. Every release produces exactly one, and a held wave later produces a second that resolves it. */
data class Verdict(
    val kind: Kind, val keyCode: Int, val rotation: Int,
    /** 1 = next, -1 = previous, 0 = the key means nothing in this rotation. */
    val action: Int,
    val reason: Reason?, val detail: String?,
    val phase: FrontInput.Phase,
    val msSinceButton: Long?, val msSinceHand: Long?,
    /** True when this resolves a wave that was held earlier. */
    val resolvesHold: Boolean,
) {
    enum class Kind { ACT, HOLD, IGNORE }
}

/** Whether the screen is ready to act on a wave, asked each time a wave is judged. */
fun interface Readiness {
    /** Null when ready, else why not (gestures off, controls open, not active, and so on). */
    fun blockedBy(): String?
}

/**
 * Everything that happens between the front sensor chip, the button lights, the wave keys and the front buttons, in one
 * place and with no Android types, so every rule can be tested by feeding it events (see docs/sensor-lights-and-modes.md).
 *
 * The chip is in gesture mode (it reports waves) or proximity mode (it reports only whether a hand is near), as in Lenovo's
 * app. The phase says which, and how long it has been awake:
 *
 *   QUIET     proximity mode. No waves arrive. A hand: SETTLING. Where a start and scheduled sleep leave the chip.
 *   SETTLING  gesture mode, [settleMs] after a hand woke the sensor. The hand is still travelling, to a button perhaps, so a
 *             wave in the direction of the buttons is held for [holdMs]: a front button going down in that time drops it,
 *             otherwise it acts late. Other waves act at once. After [settleMs]: ACTIVE.
 *   ACTIVE    gesture mode. After [idleMs] without a wave or a button release: QUIET.
 *
 * A hand is reported as proximity readings: [reading] with near true starts a [confirmMs] wait, and a far reading in that time
 * cancels it, so a moment of "near" with nobody there does not wake the sensor. A hand that stays is [hand].
 *
 * Alongside the phase, each with its own timer or flag:
 *   in use    between [start] and [stop]; while not, nothing is timed and the lights are left alone. [stop] puts the chip back
 *             in gesture mode unless the frame is asleep (then it stays in proximity mode, as the system expects).
 *   asleep    scheduled sleep, from [sleep] to [wake]. A hand is ignored. Waking switches nothing.
 *   button quiet   set by every front button event and cleared [afterButtonMs] later: a wave in this time is the hand leaving.
 *   held wave one at most, waiting [holdMs].
 *
 * Every wave key release is judged once, in this order, and the first rule that applies wins: canceled, not in use, asleep, screen
 * blocked, no action in this rotation, button quiet, cooldown, then HOLD (the reach key while SETTLING) or ACT. The caller learns the
 * verdict through [Effects.verdict]; a held wave later gets a second verdict that resolves it.
 *
 * The caller reports what happened and does what [Effects] asks. Timers go through [post] and [cancel].
 */
class FrontInput(
    private val chip: SensorChip,
    private val effects: Effects,
    private val readiness: Readiness,
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val now: () -> Long,
    private val idleMs: Long = 60_000,
    private val settleMs: Long = 3_000,
    private val holdMs: Long = FrameGestures.REACH_HOLD_MS,
    private val afterButtonMs: Long = FrameGestures.AFTER_BUTTON_MS,
    private val cooldownMs: Long = FrameGestures.COOLDOWN_MS,
    private val confirmMs: Long = FrameGestures.HAND_CONFIRM_MS,
) {
    interface Effects {
        /** The chip was switched; [result] is what the service said. Called whether or not the screen is in use. */
        fun chipSwitched(proximity: Boolean, reason: String, result: String)
        /** The lights should fade up (gesture mode) or down (proximity mode). Only called while the screen is in use. */
        fun lights(proximity: Boolean)
        /** What became of a wave key release. An ACT is to change the picture now; the other kinds are for the log. */
        fun verdict(v: Verdict)
    }

    enum class Phase { QUIET, SETTLING, ACTIVE }

    var phase = Phase.ACTIVE
        private set
    /** True while the chip is in proximity mode. Kept across [stop] and [start] while asleep, as the chip itself is. */
    val inProximity: Boolean get() = phase == Phase.QUIET
    private var inUse = false
    private var asleep = false
    private var buttonQuiet = false
    private var held: Held? = null
    private var nearAt: Long? = null
    private var lastActAt = Long.MIN_VALUE / 2
    private var lastButtonAt = Long.MIN_VALUE / 2
    private var handAt = Long.MIN_VALUE / 2
    private class Held(val action: Int, val keyCode: Int, val rotation: Int, val timer: Runnable)

    private val idle = Runnable { if (phase != Phase.QUIET) toProximity(Phase.QUIET, "idle") }
    private val settled = Runnable { if (phase == Phase.SETTLING) phase = Phase.ACTIVE }
    private val quietEnds = Runnable { buttonQuiet = false }
    private val confirmed = Runnable { hand() }

    /**
     * The screen is in use. The chip goes to proximity mode and the lights stay dark until a hand comes near, as after any quiet
     * spell (Lenovo's app starts lit, which leaves the buttons on for a minute with nobody there). If it is still in proximity
     * mode from sleep, nothing is switched.
     */
    fun start() {
        inUse = true
        if (phase != Phase.QUIET) toProximity(Phase.QUIET, "start")
    }

    /** The screen is not in use. Leaves the chip in gesture mode, which is how the system expects to find it, unless the frame is asleep. */
    fun stop() {
        inUse = false
        cancel(idle); cancel(settled); cancel(quietEnds); cancel(confirmed); nearAt = null; buttonQuiet = false
        dropHeld(Reason.STOPPED)
        if (!(asleep && phase == Phase.QUIET)) toGesture(Phase.ACTIVE, "stop")
    }

    /** Scheduled sleep began: proximity mode, as Lenovo's app does. Safe to call while stopped. */
    fun sleep() {
        asleep = true
        cancel(confirmed); nearAt = null
        dropHeld(Reason.SLEPT)
        if (phase != Phase.QUIET) toProximity(Phase.QUIET, "sleep")
    }

    /** The frame woke. Nothing is switched; the next hand brings the chip back to gesture mode. */
    fun wake() { asleep = false }

    /**
     * A proximity reading: near (a hand) or far, with the time the sensor took it ([atMs], on the same clock as [now]). A near that is
     * still near [confirmMs] later is a [hand]. A far that comes after a near of at least [confirmMs] is a hand too, even if the app was
     * too busy to see the near in time: the slow frame can deliver both readings together, and the sensor's own times tell how long
     * the hand was there.
     */
    fun reading(near: Boolean, atMs: Long = now()) {
        if (near) {
            if (!inUse || asleep || phase != Phase.QUIET) return
            nearAt = atMs
            cancel(confirmed); post(confirmed, (confirmMs - (now() - atMs)).coerceAtLeast(0))
        } else {
            val since = nearAt
            nearAt = null
            cancel(confirmed)
            if (since != null && atMs - since >= confirmMs) hand()
        }
    }

    /** A hand is near and has stayed. In proximity mode, and awake, that is the cue to go back to gesture mode. */
    fun hand() {
        nearAt = null
        cancel(confirmed)
        if (!inUse || asleep || phase != Phase.QUIET) return
        handAt = now()
        toGesture(Phase.SETTLING, "hand")
        post(settled, settleMs)
    }

    /** A wave key was released. */
    fun gestureKeyUp(keyCode: Int, rotation: Int, canceled: Boolean) {
        if (keyCode in 289..292) activity()
        val action = FrameGestures.direction(keyCode, rotation)
        val blocked: Pair<Reason, String?>? = when {
            canceled -> Reason.CANCELED to null
            !inUse -> Reason.NOT_IN_USE to null
            asleep -> Reason.ASLEEP to null
            else -> readiness.blockedBy()?.let { Reason.SCREEN_BLOCKED to it }
        }
        val reason: Pair<Reason, String?>? = blocked ?: when {
            action == 0 -> Reason.NO_ACTION to null
            buttonQuiet -> Reason.BUTTON_QUIET to null
            held != null || now() - lastActAt < cooldownMs -> Reason.COOLDOWN to null
            else -> null
        }
        if (reason != null) { say(Verdict.Kind.IGNORE, keyCode, rotation, action, reason.first, reason.second, false); return }
        if (keyCode == FrameGestures.REACH_KEY && phase == Phase.SETTLING) hold(action, keyCode, rotation)
        else act(action, keyCode, rotation, false)
    }

    /** A front button went down. A held wave was a hand reaching for it. */
    fun buttonDown() {
        armQuiet()
        dropHeld(Reason.BUTTON_PRESSED)
    }

    /** A front button was released. */
    fun buttonUp() { armQuiet(); activity() }

    private fun armQuiet() {
        if (!inUse) return
        lastButtonAt = now()
        buttonQuiet = true
        cancel(quietEnds); post(quietEnds, afterButtonMs)
    }

    /** Keeps the chip in gesture mode for another [idleMs]. Ignored in proximity mode. */
    private fun activity() {
        if (!inUse || phase == Phase.QUIET) return
        cancel(idle); post(idle, idleMs)
    }

    private fun act(action: Int, keyCode: Int, rotation: Int, afterHold: Boolean) {
        lastActAt = now()
        say(Verdict.Kind.ACT, keyCode, rotation, action, null, null, afterHold)
    }

    private fun hold(action: Int, keyCode: Int, rotation: Int) {
        say(Verdict.Kind.HOLD, keyCode, rotation, action, null, null, false)
        val timer = Runnable {
            held = null
            val why: Pair<Reason, String?>? = when {
                !inUse -> Reason.NOT_IN_USE to null
                asleep -> Reason.ASLEEP to null
                else -> readiness.blockedBy()?.let { Reason.SCREEN_BLOCKED to it } ?: if (buttonQuiet) Reason.BUTTON_QUIET to null else null
            }
            if (why != null) say(Verdict.Kind.IGNORE, keyCode, rotation, action, why.first, why.second, true)
            else act(action, keyCode, rotation, true)
        }
        held = Held(action, keyCode, rotation, timer)
        post(timer, holdMs)
    }

    /** Drops the waiting wave, saying why; true when there was one. */
    private fun dropHeld(why: Reason): Boolean {
        val h = held ?: return false
        cancel(h.timer); held = null
        say(Verdict.Kind.IGNORE, h.keyCode, h.rotation, h.action, why, null, true)
        return true
    }

    private fun say(kind: Verdict.Kind, keyCode: Int, rotation: Int, action: Int, reason: Reason?, detail: String?, resolvesHold: Boolean) {
        val t = now()
        effects.verdict(Verdict(kind, keyCode, rotation, action, reason, detail, phase,
            (t - lastButtonAt).takeIf { lastButtonAt > Long.MIN_VALUE / 4 }, (t - handAt).takeIf { handAt > Long.MIN_VALUE / 4 }, resolvesHold))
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
        cancel(idle); cancel(settled)
        dropHeld(Reason.WENT_QUIET)
        effects.chipSwitched(true, reason, result)
        if (inUse) effects.lights(true)
    }
}
