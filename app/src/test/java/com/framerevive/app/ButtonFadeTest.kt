package com.framerevive.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonFadeTest {
    private class FakeLights : LightChip {
        val calls = ArrayList<String>()
        override fun on(percent: Int): String { calls += "on$percent"; return "true" }
        override fun off(): String { calls += "off"; return "true" }
    }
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
    private fun fade(lights: FakeLights, clock: FakeClock) = ButtonFade(lights, clock::post, clock::cancel)

    @Test fun startIsFullBrightnessAtOnceOrDarkInProximityMode() {
        val l = FakeLights(); val f = fade(l, FakeClock())
        f.start(proximity = false); f.start(proximity = true)
        assertEquals(listOf("on100", "off"), l.calls)
    }

    @Test fun fadingDownStepsFivePercentEveryHundredMillisecondsThenTurnsOff() {
        val l = FakeLights(); val c = FakeClock(); val f = fade(l, c)
        f.start(false); l.calls.clear()
        f.down()
        c.advance(99); assertTrue(l.calls.isEmpty())
        c.advance(1); assertEquals(listOf("on100"), l.calls)
        c.advance(100); assertEquals("on95", l.calls.last())
        c.advance(10_000)
        assertEquals("on5", l.calls[l.calls.size - 2])
        assertEquals("off", l.calls.last())
        assertEquals("100 down to 5 is twenty levels, then off", 21, l.calls.size)
        assertEquals("a fade-down ends about two seconds after it starts", 20, l.calls.count { it.startsWith("on") })
    }

    @Test fun fadingUpClimbsFromTheLastLevelSentToFull() {
        val l = FakeLights(); val c = FakeClock(); val f = fade(l, c)
        f.start(false); f.down(); c.advance(10_000)
        l.calls.clear()
        f.up()
        c.advance(10_000)
        assertEquals("on5", l.calls.first())
        assertEquals("on100", l.calls.last())
        assertEquals(20, l.calls.size)
        assertEquals(100, f.level)
    }

    @Test fun aHandArrivingPartWayThroughAFadeOutTurnsRoundFromThere() {
        val l = FakeLights(); val c = FakeClock(); val f = fade(l, c)
        f.start(false); l.calls.clear()
        f.down(); c.advance(1000)
        val turned = f.level
        assertTrue(turned in 50..60)
        l.calls.clear()
        f.up(); c.advance(100)
        assertEquals(listOf("on$turned"), l.calls)
        c.advance(10_000)
        assertEquals(100, f.level)
    }

    @Test fun stopTurnsDarkAtOnceAndNoFadeRunsOn() {
        val l = FakeLights(); val c = FakeClock(); val f = fade(l, c)
        f.start(false); f.down(); c.advance(300); f.stop()
        l.calls.clear()
        c.advance(10_000)
        assertTrue(l.calls.isEmpty())
    }
}
