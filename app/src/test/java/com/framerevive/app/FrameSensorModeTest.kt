package com.framerevive.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSensorModeTest {
    private class FakeChip : SensorChip {
        val calls = ArrayList<String>()
        override fun gestureOn(): String { calls += "gesture"; return "ok" }
        override fun proximityOn(): String { calls += "proximity"; return "ok" }
    }

    /** A clock the test moves by hand; runnables fire when it passes their time. */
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

    private fun mode(chip: FakeChip, clock: FakeClock, log: MutableList<String> = ArrayList(), told: MutableList<Boolean> = ArrayList()) =
        FrameSensorMode(chip, clock::post, clock::cancel, idleMs = 60_000, log = { to, why -> log += "$to $why" }, onMode = { told += it },
            now = { clock.now }, settleMs = 3_000)

    @Test fun startsInGestureModeAndDropsToProximityAfterTheIdleTime() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start()
        assertEquals(listOf("gesture"), chip.calls)
        clock.advance(59_999)
        assertFalse(m.proximity)
        clock.advance(1)
        assertTrue(m.proximity)
        assertEquals(listOf("gesture", "proximity"), chip.calls)
    }

    @Test fun activityRestartsTheIdleTime() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start()
        clock.advance(50_000); m.activity()
        clock.advance(50_000)
        assertFalse("10 s of the new minute are left", m.proximity)
        clock.advance(10_000)
        assertTrue(m.proximity)
    }

    @Test fun aHandInProximityModeSwitchesBackAndRestartsTheIdleTime() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); clock.advance(60_000)
        m.handNear()
        assertFalse(m.proximity)
        assertEquals(listOf("gesture", "proximity", "gesture"), chip.calls)
        clock.advance(59_999)
        assertFalse(m.proximity)
        clock.advance(1)
        assertTrue(m.proximity)
    }

    @Test fun aHandInGestureModeDoesNothing() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); m.handNear()
        assertEquals(listOf("gesture"), chip.calls)
    }

    @Test fun activityInProximityModeDoesNotSwitchOrStartATimer() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); clock.advance(60_000)
        m.activity(); clock.advance(120_000)
        assertTrue(m.proximity)
        assertEquals(listOf("gesture", "proximity"), chip.calls)
    }

    @Test fun stopLeavesTheChipInGestureModeAndNothingFiresLater() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); clock.advance(60_000)
        m.stop()
        assertFalse(m.proximity)
        assertEquals("gesture", chip.calls.last())
        val before = chip.calls.size
        clock.advance(300_000); m.handNear(); m.activity()
        assertEquals(before, chip.calls.size)
    }

    @Test fun stopBeforeTheIdleTimeCancelsTheTimer() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); clock.advance(30_000); m.stop()
        clock.advance(300_000)
        assertEquals(listOf("gesture", "gesture"), chip.calls)
    }

    @Test fun everySwitchIsLoggedWithItsReason() {
        val chip = FakeChip(); val clock = FakeClock(); val log = ArrayList<String>(); val m = mode(chip, clock, log)
        m.start(); clock.advance(60_000); m.handNear(); m.stop()
        assertEquals(listOf("gesture start: ok", "proximity idle: ok", "gesture hand: ok", "gesture stop: ok"), log)
    }

    @Test fun sleepSwitchesToProximityModeAndAHandWhileAsleepDoesNothing() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); m.sleep()
        assertTrue(m.proximity)
        m.handNear()
        assertTrue("asleep, a hand is ignored", m.proximity)
        assertEquals(listOf("gesture", "proximity"), chip.calls)
    }

    @Test fun wakingSwitchesNothingAndTheNextHandBringsGestureModeBack() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); m.sleep(); m.wake()
        assertTrue("still proximity mode after waking", m.proximity)
        assertEquals(listOf("gesture", "proximity"), chip.calls)
        m.handNear()
        assertFalse(m.proximity)
        assertEquals("gesture", chip.calls.last())
    }

    @Test fun stoppingForSleepKeepsProximityModeAndStartingAgainDoesNotSwitch() {
        val chip = FakeChip(); val clock = FakeClock(); val told = ArrayList<Boolean>(); val m = mode(chip, clock, told = told)
        m.start(); m.sleep(); m.stop(keepProximity = true)
        assertTrue(m.proximity)
        assertEquals(listOf("gesture", "proximity"), chip.calls)
        told.clear()
        m.start()
        assertTrue(m.proximity)
        assertEquals(listOf("gesture", "proximity"), chip.calls)
        assertTrue("no light change on a start that keeps proximity mode", told.isEmpty())
    }

    @Test fun sleepWhileStoppedStillSwitchesTheChipButTellsNoOne() {
        val chip = FakeChip(); val clock = FakeClock(); val told = ArrayList<Boolean>(); val m = mode(chip, clock, told = told)
        m.start(); m.stop(); told.clear()
        m.sleep()
        assertEquals("proximity", chip.calls.last())
        assertTrue(told.isEmpty())
    }

    @Test fun theLightsAreToldEveryChangeWhileRunning() {
        val chip = FakeChip(); val clock = FakeClock(); val told = ArrayList<Boolean>(); val m = mode(chip, clock, told = told)
        m.start(); clock.advance(60_000); m.handNear(); m.sleep(); m.stop()
        assertEquals(listOf(false, true, false, true), told)
    }

    @Test fun wavesSettleForThreeSecondsAfterAHandWakesTheSensorAndNotAfterOtherSwitches() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start()
        assertFalse("starting is not a hand", m.settling())
        clock.advance(60_000)
        assertFalse("the idle drop is not a hand", m.settling())
        m.handNear()
        assertTrue(m.settling())
        clock.advance(2_999); assertTrue(m.settling())
        clock.advance(1); assertFalse("a wave after the settle time counts", m.settling())
    }

    @Test fun aHandIgnoredBecauseTheFrameSleepsStartsNoSettleTime() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); m.sleep(); m.handNear()
        assertFalse(m.settling())
    }

    @Test fun nothingSettlesWhileStopped() {
        val chip = FakeChip(); val clock = FakeClock(); val m = mode(chip, clock)
        m.start(); clock.advance(60_000); m.handNear(); m.stop()
        assertFalse(m.settling())
    }

    @Test fun onThisChipOneMeansAHandAndZeroMeansNothing() {
        assertTrue(FrameSensorMode.handPresent(1f))
        assertFalse(FrameSensorMode.handPresent(0f))
    }
}
