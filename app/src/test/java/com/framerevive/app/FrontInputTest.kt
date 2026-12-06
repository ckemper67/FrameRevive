package com.framerevive.app

import com.framerevive.app.FrontInput.Phase
import com.framerevive.app.Verdict.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FrontInputTest {
    private class FakeChip : SensorChip {
        val calls = ArrayList<String>()
        override fun gestureOn(): String { calls += "gesture"; return "ok" }
        override fun proximityOn(): String { calls += "proximity"; return "ok" }
    }

    /** What the caller was asked to do, in order. */
    private class Seen : FrontInput.Effects {
        val switched = ArrayList<String>()
        val lights = ArrayList<Boolean>()
        val verdicts = ArrayList<Verdict>()
        override fun chipSwitched(proximity: Boolean, reason: String, result: String) { switched += "${if (proximity) "proximity" else "gesture"} $reason: $result" }
        override fun lights(proximity: Boolean) { lights += proximity }
        override fun verdict(v: Verdict) { verdicts += v }
        /** The waves that changed the picture: (action, key). */
        val waves get() = verdicts.filter { it.kind == Kind.ACT }.map { it.action to it.keyCode }
        /** Every verdict as a short word: act, hold, or ignore with its reason. */
        val words get() = verdicts.map { if (it.kind == Kind.IGNORE) "ignore ${it.reason}" else it.kind.name.lowercase() }
    }

    /** A clock the test moves by hand; timers fire when it passes their time. */
    private class FakeClock {
        var now = 0L
        private val queue = ArrayList<Pair<Long, Runnable>>()
        val pendingTimers get() = queue.size
        fun post(r: Runnable, delay: Long) { queue += (now + delay) to r }
        fun cancel(r: Runnable) { queue.removeAll { it.second === r } }
        fun advance(ms: Long) {
            val end = now + ms
            while (true) {
                val next = queue.filter { it.first <= end }.minByOrNull { it.first } ?: break
                queue.remove(next); now = next.first; next.second.run()
            }
            now = end
        }
    }

    private class Rig(var blocked: String? = null) {
        val chip = FakeChip(); val seen = Seen(); val clock = FakeClock()
        val front = FrontInput(chip, seen, { blocked }, clock::post, clock::cancel, { clock.now })
        val waves get() = seen.waves
        /** The sensor awake and settled: started, a hand arrived, and the settle time is over. */
        fun awake() { front.start(); front.hand(); clock.advance(3_000) }
        fun wave(key: Int, rotation: Int = UPSIDE_DOWN, canceled: Boolean = false) = front.gestureKeyUp(key, rotation, canceled)
    }

    // ---- modes and timers -------------------------------------------------------------------------------------------

    @Test fun startsQuietAndDarkAndAHandWakesIt() {
        val r = Rig(); r.front.start()
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals(listOf("proximity"), r.chip.calls)
        assertEquals(listOf("proximity start: ok"), r.seen.switched)
        assertEquals("the lights are told to be dark, not lit", listOf(true), r.seen.lights)
        r.front.hand()
        assertEquals(Phase.SETTLING, r.front.phase)
        assertEquals(listOf("proximity", "gesture"), r.chip.calls)
        assertEquals(listOf(true, false), r.seen.lights)
    }

    @Test fun dropsToProximityModeAfterTheIdleTimeFromTheHand() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.clock.advance(59_999); assertFalse(r.front.inProximity)
        r.clock.advance(1); assertEquals(Phase.QUIET, r.front.phase)
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
    }

    @Test fun aWaveOrAButtonReleaseRestartsTheIdleTime() {
        val r = Rig(); r.awake()
        r.clock.advance(50_000); r.front.buttonUp()
        r.clock.advance(50_000); assertEquals(Phase.ACTIVE, r.front.phase)
        r.clock.advance(10_000); assertEquals(Phase.QUIET, r.front.phase)
        val q = Rig(blocked = "controls open"); q.awake()
        q.clock.advance(50_000); q.wave(290)
        q.clock.advance(59_999); assertEquals("a wave the screen was not ready for still counts", Phase.ACTIVE, q.front.phase)
    }

    @Test fun aHandBecomesSettlingThenActive() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.clock.advance(2_999); assertEquals(Phase.SETTLING, r.front.phase)
        r.clock.advance(1); assertEquals(Phase.ACTIVE, r.front.phase)
        r.clock.advance(57_000); assertEquals("the idle time began when the hand came", Phase.QUIET, r.front.phase)
    }

    @Test fun aHandWhileAwakeOrWhileStoppedDoesNothing() {
        val r = Rig(); r.awake(); r.front.hand()
        assertEquals(listOf("proximity", "gesture"), r.chip.calls)
        val s = Rig(); s.front.start(); s.front.sleep(); s.front.stop(); s.front.hand()
        assertEquals(Phase.QUIET, s.front.phase)
        assertEquals(listOf("proximity"), s.chip.calls)
    }

    @Test fun activityInProximityModeDoesNotSwitchOrStartATimer() {
        val r = Rig(); r.front.start()
        r.front.buttonUp(); r.clock.advance(120_000)
        assertEquals(listOf("proximity"), r.chip.calls)
    }

    @Test fun stopLeavesTheChipInGestureModeAndNothingFiresLater() {
        val r = Rig(); r.awake()
        r.front.stop()
        assertFalse(r.front.inProximity)
        assertEquals("gesture", r.chip.calls.last())
        val before = r.chip.calls.size
        r.clock.advance(300_000); r.front.hand(); r.front.buttonUp()
        assertEquals(before, r.chip.calls.size)
        assertEquals("no timer is left", 0, r.clock.pendingTimers)
    }

    @Test fun startingAgainAfterAStopIsDarkAgain() {
        val r = Rig(); r.awake(); r.front.stop(); r.seen.lights.clear()
        r.front.start()
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals("proximity", r.chip.calls.last())
        assertEquals(listOf(true), r.seen.lights)
    }

    // ---- proximity readings -----------------------------------------------------------------------------------------

    @Test fun aNearReadingThatStaysIsAHandAfterTheConfirmTime() {
        val r = Rig(); r.front.start()
        r.front.reading(true)
        r.clock.advance(9); assertEquals(Phase.QUIET, r.front.phase)
        r.clock.advance(1); assertEquals(Phase.SETTLING, r.front.phase)
        assertEquals("gesture", r.chip.calls.last())
    }

    /** Seen on 2026-12-06: a "hand" with nobody there lit the buttons. A near that goes away again is not one. */
    @Test fun aNearReadingThatGoesAwayAgainIsNotAHand() {
        val r = Rig(); r.front.start()
        r.front.reading(true)
        r.clock.advance(5); r.front.reading(false)
        r.clock.advance(5_000)
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals(listOf("proximity"), r.chip.calls)
        assertEquals("the lights were never lit", listOf(true), r.seen.lights)
    }

    /** The durations measured on the frame on 2026-12-06: false blips of 5, 7 and 8 ms; real passes of 12 ms and 38 ms. */
    @Test fun theMeasuredBlipsAreRejectedAndTheMeasuredPassesAreAccepted() {
        for (blip in listOf(5L, 7L, 8L)) {
            val r = Rig(); r.front.start()
            r.front.reading(true); r.clock.advance(blip); r.front.reading(false); r.clock.advance(1_000)
            assertEquals("a $blip ms blip", Phase.QUIET, r.front.phase)
        }
        for (pass in listOf(12L, 38L)) {
            val r = Rig(); r.front.start()
            r.front.reading(true); r.clock.advance(pass); r.front.reading(false)
            assertEquals("a $pass ms pass woke the sensor", Phase.SETTLING, r.front.phase)
        }
    }

    /** The slow frame can deliver the near and the far together, late; the sensor's own times say how long the hand was there. */
    @Test fun aPassSeenLateIsJudgedByTheSensorsTimesNotByWhenTheAppSawIt() {
        val pass = Rig(); pass.front.start()
        pass.clock.advance(50)
        pass.front.reading(true, atMs = 0); pass.front.reading(false, atMs = 12)
        assertEquals("a 12 ms pass delivered 50 ms late still wakes the sensor", Phase.SETTLING, pass.front.phase)
        val blip = Rig(); blip.front.start()
        blip.clock.advance(50)
        blip.front.reading(true, atMs = 0); blip.front.reading(false, atMs = 8)
        blip.clock.advance(1_000)
        assertEquals("an 8 ms blip delivered late is still a blip", Phase.QUIET, blip.front.phase)
    }

    @Test fun aFarReadingWithNothingWaitingChangesNothing() {
        val r = Rig(); r.front.start(); r.front.reading(false)
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals(0, r.clock.pendingTimers)
    }

    @Test fun aNearReadingWhileAwakeAsleepOrStoppedStartsNothing() {
        val a = Rig(); a.awake(); a.front.reading(true)
        val s = Rig(); s.front.start(); s.front.sleep(); s.front.reading(true)
        val t = Rig(); t.front.start(); t.front.stop(); t.front.reading(true)
        for (r in listOf(a, s, t)) { r.clock.advance(1_000) }
        assertEquals(Phase.ACTIVE, a.front.phase)
        assertEquals(Phase.QUIET, s.front.phase)
        assertEquals(Phase.ACTIVE, t.front.phase)
        assertEquals(listOf("proximity"), s.chip.calls)
    }

    @Test fun sleepingOrStoppingWhileAReadingWaitsCancelsIt() {
        val s = Rig(); s.front.start(); s.front.reading(true); s.front.sleep(); s.front.wake(); s.clock.advance(1_000)
        assertEquals(Phase.QUIET, s.front.phase)
        val t = Rig(); t.front.start(); t.front.reading(true); t.front.stop(); t.clock.advance(1_000)
        assertEquals("no timer is left", 0, t.clock.pendingTimers)
    }

    // ---- sleep ------------------------------------------------------------------------------------------------------

    @Test fun sleepSwitchesToProximityModeAndAHandWhileAsleepDoesNothing() {
        val r = Rig(); r.awake(); r.front.sleep()
        assertEquals(Phase.QUIET, r.front.phase)
        r.front.hand()
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
    }

    @Test fun wakingSwitchesNothingAndTheNextHandBringsGestureModeBack() {
        val r = Rig(); r.awake(); r.front.sleep(); r.front.wake()
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
        r.front.hand()
        assertEquals(Phase.SETTLING, r.front.phase)
        assertEquals("gesture", r.chip.calls.last())
    }

    @Test fun sleepingWhileQuietSwitchesNothingMore() {
        val r = Rig(); r.front.start(); r.front.sleep()
        assertEquals(listOf("proximity"), r.chip.calls)
    }

    @Test fun stoppingWhileAsleepKeepsProximityModeAndStartingAgainSwitchesNothing() {
        val r = Rig(); r.awake(); r.front.sleep(); r.front.stop()
        assertTrue(r.front.inProximity)
        r.seen.lights.clear()
        r.front.start()
        assertTrue(r.front.inProximity)
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
        assertTrue("no light change on a start that keeps proximity mode", r.seen.lights.isEmpty())
    }

    @Test fun stoppingWhileAwakeRestoresGestureModeEvenAfterTheFrameWasAsleepEarlier() {
        val r = Rig(); r.awake(); r.front.sleep(); r.front.wake(); r.front.stop()
        assertEquals("gesture", r.chip.calls.last())
    }

    @Test fun sleepWhileStoppedStillSwitchesTheChipButLightsNothing() {
        val r = Rig(); r.awake(); r.front.stop(); r.seen.lights.clear()
        r.front.sleep()
        assertEquals("proximity", r.chip.calls.last())
        assertTrue(r.seen.lights.isEmpty())
    }

    @Test fun theLightsAreToldEveryChangeWhileInUseAndEverySwitchIsLoggedWithItsReason() {
        val r = Rig(); r.front.start(); r.front.hand(); r.clock.advance(60_000); r.front.hand(); r.front.sleep(); r.front.wake(); r.front.stop()
        assertEquals(listOf(true, false, true, false, true), r.seen.lights)
        assertEquals(listOf("proximity start: ok", "gesture hand: ok", "proximity idle: ok", "gesture hand: ok", "proximity sleep: ok", "gesture stop: ok"), r.seen.switched)
    }

    // ---- verdicts ---------------------------------------------------------------------------------------------------

    @Test fun aWaveActsAtOnceWhenTheSensorHasBeenAwakeForAWhile() {
        val r = Rig(); r.awake()
        r.wave(FrameGestures.REACH_KEY)
        assertEquals(listOf(1 to 289), r.waves)
        assertEquals(listOf("act"), r.seen.words)
    }

    @Test fun theWaveToTheButtonsIsHeldAfterAHandThenActsLate() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(289)
        assertTrue("held, not acted on", r.waves.isEmpty())
        assertEquals(listOf("hold"), r.seen.words)
        r.clock.advance(999); assertTrue(r.waves.isEmpty())
        r.clock.advance(1); assertEquals(listOf(1 to 289), r.waves)
        assertEquals(listOf("hold", "act"), r.seen.words)
        assertTrue("the second verdict says it resolves the hold", r.seen.verdicts.last().resolvesHold)
    }

    /** The reach seen on 2026-12-06: a hand woke the sensor, a wave came 1.1 s later and a Star press 0.74 s after that. */
    @Test fun theRealReachIsDroppedByTheStarPress() {
        val r = Rig(); r.front.start()
        r.front.hand()
        r.clock.advance(1_132); r.wave(289)
        r.clock.advance(744); r.front.buttonDown()
        r.clock.advance(10_000)
        assertTrue("the picture did not change", r.waves.isEmpty())
        assertEquals(listOf("hold", "ignore BUTTON_PRESSED"), r.seen.words)
        assertTrue(r.seen.verdicts.last().resolvesHold)
    }

    /** Seen on 2026-12-06 at rotation 2: Star pressed to remove a star, and a wave to the right 0.7 s later moved the picture away. */
    @Test fun theRealHandLeavingAfterAStarPressIsIgnored() {
        val r = Rig(); r.awake()
        r.front.buttonDown()
        r.clock.advance(707); r.wave(290)
        assertTrue("the picture did not move", r.waves.isEmpty())
        assertEquals(listOf("ignore BUTTON_QUIET"), r.seen.words)
        assertEquals(707L, r.seen.verdicts.single().msSinceButton)
    }

    @Test fun theOtherDirectionActsAtOnceEvenRightAfterAHand() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(290)
        assertEquals(listOf(-1 to 290), r.waves)
    }

    @Test fun theWaveToTheButtonsActsAtOnceOnceTheSettleTimeIsOver() {
        val r = Rig(); r.front.start(); r.front.hand(); r.clock.advance(3_000)
        r.wave(289)
        assertEquals(listOf(1 to 289), r.waves)
    }

    @Test fun eachReasonForNotActingIsNamed() {
        val canceled = Rig(); canceled.awake(); canceled.wave(290, canceled = true)
        assertEquals(listOf("ignore CANCELED"), canceled.seen.words)

        val notInUse = Rig(); notInUse.awake(); notInUse.front.stop(); notInUse.wave(290)
        assertEquals(listOf("ignore NOT_IN_USE"), notInUse.seen.words)

        val asleep = Rig(); asleep.awake(); asleep.front.sleep(); asleep.wave(290)
        assertEquals(listOf("ignore ASLEEP"), asleep.seen.words)

        val blocked = Rig(blocked = "controls open"); blocked.awake(); blocked.wave(290)
        assertEquals(listOf("ignore SCREEN_BLOCKED"), blocked.seen.words)
        assertEquals("controls open", blocked.seen.verdicts.single().detail)

        val noAction = Rig(); noAction.awake(); noAction.wave(291)
        assertEquals(listOf("ignore NO_ACTION"), noAction.seen.words)
        assertEquals(0, noAction.seen.verdicts.single().action)

        val quiet = Rig(); quiet.awake(); quiet.front.buttonUp(); quiet.clock.advance(100); quiet.wave(290)
        assertEquals(listOf("ignore BUTTON_QUIET"), quiet.seen.words)

        val cooldown = Rig(); cooldown.awake(); cooldown.wave(290); cooldown.clock.advance(999); cooldown.wave(290)
        assertEquals(listOf("act", "ignore COOLDOWN"), cooldown.seen.words)
    }

    @Test fun keys293And294AreLoggedAsHavingNoAction() {
        val r = Rig(); r.awake()
        r.wave(293); r.wave(294)
        assertEquals(listOf("ignore NO_ACTION", "ignore NO_ACTION"), r.seen.words)
    }

    @Test fun theCooldownEndsAfterOneSecond() {
        val r = Rig(); r.awake()
        r.wave(290)
        r.clock.advance(1_000); r.wave(290)
        assertEquals(2, r.waves.size)
    }

    @Test fun aHeldWaveThatIsDroppedDoesNotUseUpTheCooldown() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(289)
        r.clock.advance(300); r.front.buttonDown()
        r.clock.advance(1_500); r.wave(290)
        assertEquals("the next wave acts: nothing was accepted by the dropped one", listOf(-1 to 290), r.waves)
    }

    @Test fun whileAWaveIsHeldAnotherWaveWaitsForItsCooldown() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(289)
        r.clock.advance(400); r.wave(290)
        assertEquals(listOf("hold", "ignore COOLDOWN"), r.seen.words)
    }

    @Test fun aSecondReachWaveAfterTheCooldownIsHeldInItsTurn() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(289)
        r.clock.advance(1_000); assertEquals("the first acted when its second was up", 1, r.waves.size)
        r.clock.advance(1_000); r.wave(289)
        assertEquals("the second is held, not acted on", 1, r.waves.size)
        r.clock.advance(1_000); assertEquals(2, r.waves.size)
    }

    @Test fun wavesCountAgainOnceTheTimeAfterTheLastButtonEventIsOver() {
        val r = Rig(); r.awake()
        r.front.buttonDown()
        r.clock.advance(200); r.front.buttonUp()
        r.clock.advance(1_499); r.wave(290)
        assertTrue("1.5 s after the release is still too soon", r.waves.isEmpty())
        r.clock.advance(1); r.wave(290)
        assertEquals(listOf(-1 to 290), r.waves)
    }

    @Test fun aHeldButtonKeepsWavesOutForAsLongAsItsRepeatsArrive() {
        val r = Rig(); r.awake()
        for (i in 0 until 10) { r.front.buttonDown(); r.clock.advance(500) }
        r.wave(290)
        assertTrue(r.waves.isEmpty())
    }

    @Test fun aStrayButtonReleaseOnlyQuietsWavesForAMoment() {
        val r = Rig(); r.awake()
        r.front.buttonUp(); r.clock.advance(1_500); r.wave(290)
        assertEquals(1, r.waves.size)
    }

    @Test fun aButtonAlsoDropsAHeldReachWaveAndWavesStayOutAfterwards() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(289)
        r.clock.advance(500); r.front.buttonDown()
        r.clock.advance(700); r.wave(290)
        r.clock.advance(5_000)
        assertTrue(r.waves.isEmpty())
        assertEquals(listOf("hold", "ignore BUTTON_PRESSED", "ignore BUTTON_QUIET"), r.seen.words)
    }

    @Test fun sleepingOrStoppingDropsAHeldWaveAndSaysWhy() {
        for ((how, reason) in listOf<Pair<(Rig) -> Unit, Reason>>(
            ({ r: Rig -> r.front.sleep() }) to Reason.SLEPT,
            ({ r: Rig -> r.front.stop() }) to Reason.STOPPED,
        )) {
            val r = Rig(); r.front.start(); r.front.hand()
            r.wave(289); how(r); r.clock.advance(5_000)
            assertTrue(r.waves.isEmpty())
            assertEquals(listOf("hold", "ignore $reason"), r.seen.words)
            assertTrue(r.seen.verdicts.last().resolvesHold)
        }
    }

    @Test fun aHeldWaveIsJudgedAgainWhenItsTimeIsUp() {
        val r = Rig(); r.front.start(); r.front.hand()
        r.wave(289)
        r.clock.advance(500); r.blocked = "controls open"
        r.clock.advance(500)
        assertTrue(r.waves.isEmpty())
        assertEquals(listOf("hold", "ignore SCREEN_BLOCKED"), r.seen.words)
    }

    @Test fun aButtonPressWithNothingHeldSaysNothing() {
        val r = Rig(); r.front.start(); r.front.buttonDown()
        assertTrue(r.seen.verdicts.isEmpty())
    }

    // ---- every rotation ---------------------------------------------------------------------------------------------

    /** The key does what Lenovo's table says for each rotation; the reach key is held only where it is a wave at all. */
    @Test fun everyRotationActsOnItsOwnKeysAndHoldsTheReachKeyOnlyWhereItIsAWave() {
        val table = mapOf(
            0 to listOf(289 to -1, 290 to 1),
            1 to listOf(291 to 1, 292 to -1),
            2 to listOf(289 to 1, 290 to -1),
            3 to listOf(291 to -1, 292 to 1),
        )
        for ((rotation, keys) in table) for ((key, action) in keys) {
            val r = Rig(); r.front.start(); r.front.hand()
            r.wave(key, rotation)
            if (key == FrameGestures.REACH_KEY) {
                assertTrue("rotation $rotation key $key is held", r.waves.isEmpty())
                r.clock.advance(1_000)
            }
            assertEquals("rotation $rotation key $key", listOf(action to key), r.waves)
        }
    }

    @Test fun theReachKeyIsNotAWaveInLandscapeSoNothingIsHeldAndTheLogSaysSo() {
        for (rotation in listOf(1, 3)) {
            val r = Rig(); r.front.start(); r.front.hand()
            r.wave(289, rotation)
            r.clock.advance(5_000)
            assertTrue("rotation $rotation", r.waves.isEmpty())
            assertEquals(listOf("ignore NO_ACTION"), r.seen.words)
            assertEquals(rotation, r.seen.verdicts.single().rotation)
        }
    }

    @Test fun onThisChipOneMeansAHandAndZeroMeansNothing() {
        assertTrue(ProximityHand.handPresent(1f))
        assertFalse(ProximityHand.handPresent(0f))
    }

    // ---- invariants over random sequences ---------------------------------------------------------------------------

    /**
     * Random sequences of every event, on every rotation, checked against rules that must always hold. The seed is in the failure
     * message, so a failing sequence can be replayed.
     */
    @Test fun randomSequencesKeepTheInvariants() {
        for (rotation in 0..3) for (seed in 1..60) {
            val rnd = Random(seed * 10 + rotation)
            val r = Rig(); var inUse = false; var asleep = false
            var releases = 0; var verdictsAtRelease = 0
            var lastButton = Long.MIN_VALUE / 2
            val log = ArrayList<String>()
            fun check(msg: String, ok: Boolean) { assertTrue("rotation $rotation seed $seed: $msg\n${log.takeLast(12).joinToString("\n")}", ok) }
            repeat(250) {
                val before = r.seen.verdicts.size
                val event = rnd.nextInt(15)
                var release = false
                when (event) {
                    0 -> { r.front.start(); inUse = true; log += "start" }
                    1 -> { r.front.stop(); inUse = false; lastButton = Long.MIN_VALUE / 2; log += "stop" }
                    2 -> { r.front.sleep(); asleep = true; log += "sleep" }
                    3 -> { r.front.wake(); asleep = false; log += "wake" }
                    4, 5 -> { r.front.hand(); log += "hand" }
                    6, 7, 8 -> { val k = 289 + rnd.nextInt(6); r.front.gestureKeyUp(k, rotation, rnd.nextInt(10) == 0); release = true; log += "wave $k" }
                    9 -> { r.front.buttonDown(); if (inUse) lastButton = r.clock.now; log += "down" }
                    10 -> { r.front.buttonUp(); if (inUse) lastButton = r.clock.now; log += "up" }
                    11 -> { r.blocked = if (rnd.nextBoolean()) "controls open" else null; log += "blocked=${r.blocked}" }
                    12 -> { r.clock.advance(rnd.nextLong(0, 4_000)); log += "advance" }
                    13 -> { r.front.reading(true); log += "near" }
                    else -> { r.front.reading(false); log += "far" }
                }
                if (release) {
                    releases++
                    val added = r.seen.verdicts.drop(before).filter { !it.resolvesHold }
                    check("exactly one verdict per wave key release, got ${added.size}", added.size == 1)
                    verdictsAtRelease += added.size
                }
                // a wave never changes the picture within the after-button time of a button event
                r.seen.verdicts.drop(before).filter { it.kind == Kind.ACT }.forEach {
                    check("an act ${r.clock.now - lastButton} ms after a button event", r.clock.now - lastButton >= FrameGestures.AFTER_BUTTON_MS)
                    check("an act while not in use", inUse)
                    check("an act while asleep", !asleep)
                }
                // the chip's mode agrees with the phase while the screen is in use
                if (inUse && r.chip.calls.isNotEmpty()) check("chip ${r.chip.calls.last()} but phase ${r.front.phase}", (r.chip.calls.last() == "proximity") == (r.front.phase == Phase.QUIET))
                // a start is quiet unless nothing was switched because the chip was kept in proximity mode
                if (event == 0) check("a start is quiet", r.front.phase == Phase.QUIET)
                // a held wave is resolved exactly once: holds and resolutions never get out of step
                val holds = r.seen.verdicts.count { it.kind == Kind.HOLD }; val resolved = r.seen.verdicts.count { it.resolvesHold }
                check("$resolved resolutions for $holds holds", resolved <= holds && holds - resolved <= 1)
            }
            check("every release was judged", releases == verdictsAtRelease)
            // after a stop nothing is left running
            r.front.stop(); r.clock.advance(10 * 60_000)
            check("a timer fired after stop", r.clock.pendingTimers == 0)
            if (!asleep) check("stopped awake leaves the chip in gesture mode", r.chip.calls.last() == "gesture")
            else check("stopped asleep leaves the chip in proximity mode", r.chip.calls.last() == "proximity")
        }
    }

    companion object { private const val UPSIDE_DOWN = 2 }
}
