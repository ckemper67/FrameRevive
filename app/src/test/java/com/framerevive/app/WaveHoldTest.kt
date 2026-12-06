package com.framerevive.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveHoldTest {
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

    @Test fun aHeldWaveRunsWhenTheTimeIsUp() {
        val c = FakeClock(); val h = WaveHold(c::post, c::cancel, 1000); val ran = ArrayList<String>()
        h.hold { ran += "wave" }
        assertTrue(h.pending)
        c.advance(999); assertTrue(ran.isEmpty())
        c.advance(1); assertEquals(listOf("wave"), ran)
        assertFalse(h.pending)
    }

    @Test fun aButtonPressInTimeDropsTheWave() {
        val c = FakeClock(); val h = WaveHold(c::post, c::cancel, 1000); val ran = ArrayList<String>()
        h.hold { ran += "wave" }
        c.advance(740)
        assertTrue("there was a wave to drop", h.cancel())
        c.advance(5000)
        assertTrue(ran.isEmpty())
        assertFalse(h.pending)
    }

    @Test fun cancellingWithNothingWaitingSaysSo() {
        val c = FakeClock(); val h = WaveHold(c::post, c::cancel, 1000)
        assertFalse(h.cancel())
    }

    @Test fun aNewerHeldWaveReplacesOneStillWaiting() {
        val c = FakeClock(); val h = WaveHold(c::post, c::cancel, 1000); val ran = ArrayList<String>()
        h.hold { ran += "first" }
        c.advance(500)
        h.hold { ran += "second" }
        c.advance(999); assertTrue(ran.isEmpty())
        c.advance(1); assertEquals(listOf("second"), ran)
    }

    @Test fun theReachWaveIsTheSameKeyForEveryRotation() {
        // The held key is a sensor direction, so it does the opposite thing when the frame hangs the other way up.
        assertEquals(1, FrameGestures.direction(FrameGestures.REACH_KEY, 2))
        assertEquals(-1, FrameGestures.direction(FrameGestures.REACH_KEY, 0))
    }
}
