package com.framerevive.app

import com.framerevive.app.FrontInput.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val waves = ArrayList<Pair<Int, Int>>()
        val notes = ArrayList<String>()
        override fun chipSwitched(proximity: Boolean, reason: String, result: String) { switched += "${if (proximity) "proximity" else "gesture"} $reason: $result" }
        override fun lights(proximity: Boolean) { lights += proximity }
        override fun wave(action: Int, keyCode: Int) { waves += action to keyCode }
        override fun note(type: String, fields: Map<String, Any?>) { notes += type + (fields["reason"]?.let { ": $it" } ?: "") }
    }

    /** A clock the test moves by hand; timers fire when it passes their time. */
    private class FakeClock {
        var now = 0L
        private val queue = ArrayList<Pair<Long, Runnable>>()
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

    private class Rig {
        val chip = FakeChip(); val seen = Seen(); val clock = FakeClock()
        val front = FrontInput(chip, seen, clock::post, clock::cancel, { clock.now })
        val waves get() = seen.waves
        /** The sensor awake and settled: started, a hand arrived, and the settle time is over. */
        fun awake() { front.start(); front.hand(); clock.advance(3_000) }
    }

    private val UPSIDE_DOWN = 2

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
        val q = Rig(); q.awake()
        q.clock.advance(50_000); q.front.gestureKeyUp(290, UPSIDE_DOWN, canceled = false, accepting = false)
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
        val s = Rig(); s.front.start(); s.front.stop(keepProximity = true); s.front.hand()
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
    }

    @Test fun stopBeforeTheIdleTimeCancelsTheTimer() {
        val r = Rig(); r.awake(); r.clock.advance(30_000); r.front.stop(); r.clock.advance(300_000)
        assertEquals(listOf("proximity", "gesture", "gesture"), r.chip.calls)
    }

    @Test fun startingAgainAfterAStopIsDarkAgain() {
        val r = Rig(); r.awake(); r.front.stop(); r.seen.lights.clear()
        r.front.start()
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals("proximity", r.chip.calls.last())
        assertEquals(listOf(true), r.seen.lights)
    }

    // ---- sleep ------------------------------------------------------------------------------------------------------

    @Test fun sleepSwitchesToProximityModeAndAHandWhileAsleepDoesNothing() {
        val r = Rig(); r.awake(); r.front.sleep()
        assertEquals(Phase.SLEEPING, r.front.phase)
        r.front.hand()
        assertEquals(Phase.SLEEPING, r.front.phase)
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
    }

    @Test fun wakingSwitchesNothingAndTheNextHandBringsGestureModeBack() {
        val r = Rig(); r.awake(); r.front.sleep(); r.front.wake()
        assertEquals(Phase.QUIET, r.front.phase)
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
        r.front.hand()
        assertEquals(Phase.SETTLING, r.front.phase)
        assertEquals("gesture", r.chip.calls.last())
    }

    @Test fun sleepingWhileQuietSwitchesNothingMore() {
        val r = Rig(); r.front.start(); r.front.sleep()
        assertEquals(Phase.SLEEPING, r.front.phase)
        assertEquals(listOf("proximity"), r.chip.calls)
    }

    @Test fun stoppingForSleepKeepsProximityModeAndStartingAgainSwitchesNothing() {
        val r = Rig(); r.awake(); r.front.sleep(); r.front.stop(keepProximity = true)
        assertTrue(r.front.inProximity)
        r.seen.lights.clear()
        r.front.start()
        assertTrue(r.front.inProximity)
        assertEquals(listOf("proximity", "gesture", "proximity"), r.chip.calls)
        assertTrue("no light change on a start that keeps proximity mode", r.seen.lights.isEmpty())
    }

    @Test fun sleepWhileStoppedStillSwitchesTheChipButLightsNothing() {
        val r = Rig(); r.awake(); r.front.stop(); r.seen.lights.clear()
        r.front.sleep()
        assertEquals("proximity", r.chip.calls.last())
        assertTrue(r.seen.lights.isEmpty())
    }

    @Test fun theLightsAreToldEveryChangeWhileInUseAndEverySwitchIsLoggedWithItsReason() {
        val r = Rig(); r.front.start(); r.front.hand(); r.clock.advance(60_000); r.front.hand(); r.front.sleep(); r.front.stop()
        assertEquals(listOf(true, false, true, false, true), r.seen.lights)
        assertEquals(listOf("proximity start: ok", "gesture hand: ok", "proximity idle: ok", "gesture hand: ok", "proximity sleep: ok", "gesture stop: ok"), r.seen.switched)
    }

    // ---- waves ------------------------------------------------------------------------------------------------------

    @Test fun aWaveActsAtOnceWhenTheSensorHasBeenAwakeForAWhile() {
        val r = Rig(); r.awake()
        r.front.gestureKeyUp(FrameGestures.REACH_KEY, UPSIDE_DOWN, false, true)
        assertEquals(listOf(1 to 289), r.waves)
        assertTrue(r.seen.notes.isEmpty())
    }

    @Test fun theWaveToTheButtonsIsHeldAfterAHandThenActsLate() {
        val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand()
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        assertTrue("held, not acted on", r.waves.isEmpty())
        assertEquals(listOf("held"), r.seen.notes)
        r.clock.advance(999); assertTrue(r.waves.isEmpty())
        r.clock.advance(1); assertEquals(listOf(1 to 289), r.waves)
    }

    /** The reach seen on 2026-12-06: a hand woke the sensor, a wave came 1.1 s later and a Star press 0.74 s after that. */
    @Test fun theRealReachIsDroppedByTheStarPress() {
        val r = Rig(); r.front.start(); r.clock.advance(60_000)
        r.front.hand()
        r.clock.advance(1_132); r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        r.clock.advance(744); r.front.buttonDown(FrameButtons.STAR, UPSIDE_DOWN)
        r.clock.advance(10_000)
        assertTrue("the picture did not change", r.waves.isEmpty())
        assertEquals(listOf("held", "ignored: a button was pressed"), r.seen.notes)
    }

    @Test fun theOtherDirectionActsAtOnceEvenRightAfterAHand() {
        val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand()
        r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        assertEquals(listOf(-1 to 290), r.waves)
    }

    @Test fun theWaveToTheButtonsActsAtOnceOnceTheSettleTimeIsOver() {
        val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand(); r.clock.advance(3_000)
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        assertEquals(listOf(1 to 289), r.waves)
    }

    @Test fun aWaveTheScreenIsNotReadyForOrACanceledOneDoesNothingButTheCooldownIsNotUsedUp() {
        val r = Rig(); r.awake()
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, accepting = false)
        r.front.gestureKeyUp(289, UPSIDE_DOWN, canceled = true, accepting = true)
        assertTrue(r.waves.isEmpty())
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        assertEquals(1, r.waves.size)
    }

    @Test fun theCooldownStillStopsADoubleWave() {
        val r = Rig(); r.awake()
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        r.clock.advance(999); r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        r.clock.advance(1); r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        assertEquals(2, r.waves.size)
    }

    @Test fun aSecondReachWaveAfterTheCooldownIsHeldInItsTurn() {
        val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand()
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        r.clock.advance(1_000); assertEquals("the first one acted when its second was up", 1, r.waves.size)
        r.clock.advance(1); r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        assertEquals("the second is held, not acted on", 1, r.waves.size)
        r.clock.advance(1_000); assertEquals(2, r.waves.size)
    }

    @Test fun sleepingOrStoppingDropsAHeldWaveWithoutAButtonPress() {
        val a = Rig(); a.front.start(); a.clock.advance(60_000); a.front.hand()
        a.front.gestureKeyUp(289, UPSIDE_DOWN, false, true); a.front.sleep(); a.clock.advance(5_000)
        assertTrue(a.waves.isEmpty())
        val b = Rig(); b.front.start(); b.clock.advance(60_000); b.front.hand()
        b.front.gestureKeyUp(289, UPSIDE_DOWN, false, true); b.front.stop(); b.clock.advance(5_000)
        assertTrue(b.waves.isEmpty())
        assertEquals("only the hold is logged, never an ignored press", listOf("held"), b.seen.notes)
    }

    /** Seen on 2026-12-06 at rotation 2: Star pressed to remove a star, and a wave to the right 0.7 s later moved the picture away. */
    @Test fun theRealHandLeavingAfterAStarPressIsIgnored() {
        val r = Rig(); r.awake()
        r.front.buttonDown(FrameButtons.STAR, UPSIDE_DOWN)
        r.clock.advance(707); r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        assertTrue("the picture did not move", r.waves.isEmpty())
        assertEquals(listOf("ignored: hand leaving a button"), r.seen.notes)
    }

    @Test fun wavesCountAgainOnceTheTimeAfterTheLastButtonEventIsOver() {
        val r = Rig(); r.awake()
        r.front.buttonDown(FrameButtons.STAR, UPSIDE_DOWN)
        r.clock.advance(200); r.front.buttonUp()
        r.clock.advance(1_499); r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        assertTrue("1.5 s after the release is still too soon", r.waves.isEmpty())
        r.clock.advance(1); r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        assertEquals(listOf(-1 to 290), r.waves)
    }

    @Test fun aHeldButtonKeepsWavesOutForAsLongAsItsRepeatsArrive() {
        val r = Rig(); r.awake()
        for (i in 0 until 10) { r.front.buttonDown(FrameButtons.STAR, UPSIDE_DOWN); r.clock.advance(500) }
        r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        assertTrue(r.waves.isEmpty())
    }

    @Test fun anIgnoredWaveDoesNotUseUpTheCooldown() {
        val r = Rig(); r.awake()
        r.front.buttonUp()
        r.clock.advance(100); r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        r.clock.advance(1_400); r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        assertEquals(1, r.waves.size)
    }

    @Test fun aButtonAlsoDropsAHeldReachWaveAndWavesStayOutAfterwards() {
        val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand()
        r.front.gestureKeyUp(289, UPSIDE_DOWN, false, true)
        r.clock.advance(500); r.front.buttonDown(FrameButtons.STAR, UPSIDE_DOWN)
        r.clock.advance(700); r.front.gestureKeyUp(290, UPSIDE_DOWN, false, true)
        r.clock.advance(5_000)
        assertTrue(r.waves.isEmpty())
        assertEquals(listOf("held", "ignored: a button was pressed", "ignored: hand leaving a button"), r.seen.notes)
    }

    @Test fun aButtonPressWithNothingHeldLogsNothing() {
        val r = Rig(); r.front.start(); r.front.buttonDown(FrameButtons.PLUS, UPSIDE_DOWN)
        assertTrue(r.seen.notes.isEmpty())
    }

    // ---- every rotation ---------------------------------------------------------------------------------------------

    /** The key does what Lenovo's table says for each rotation; the reach key is held only where it is a wave at all. */
    @Test fun everyRotationActsOnItsOwnKeysAndHoldsTheReachKeyOnlyWhereItIsAWave() {
        // rotation -> (key, action) the table gives; portrait uses 289/290, landscape 291/292
        val table = mapOf(
            0 to listOf(289 to -1, 290 to 1),
            1 to listOf(291 to 1, 292 to -1),
            2 to listOf(289 to 1, 290 to -1),
            3 to listOf(291 to -1, 292 to 1),
        )
        for ((rotation, keys) in table) for ((key, action) in keys) {
            val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand()
            r.front.gestureKeyUp(key, rotation, false, true)
            if (key == FrameGestures.REACH_KEY) {
                assertTrue("rotation $rotation key $key is held", r.waves.isEmpty())
                r.clock.advance(1_000)
            }
            assertEquals("rotation $rotation key $key", listOf(action to key), r.waves)
        }
    }

    @Test fun theReachKeyIsNotAWaveInLandscapeSoNothingIsHeldAndNothingHappens() {
        for (rotation in listOf(1, 3)) {
            val r = Rig(); r.front.start(); r.clock.advance(60_000); r.front.hand()
            r.front.gestureKeyUp(289, rotation, false, true)
            r.clock.advance(5_000)
            assertTrue("rotation $rotation", r.waves.isEmpty())
            assertTrue(r.seen.notes.isEmpty())
        }
    }

    @Test fun onThisChipOneMeansAHandAndZeroMeansNothing() {
        assertTrue(ProximityHand.handPresent(1f))
        assertFalse(ProximityHand.handPresent(0f))
    }
}
