package com.framerevive.app

import java.io.IOException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class CheckRoundTest {
    private class Fixture {
        val waits = ArrayList<Long>(); val queued = ArrayDeque<Runnable>()
        val round = CheckRound(network = { it.run() }, later = { ms, job -> waits += ms; queued += job }, random = Random(5))
        var attempts = 0; var finished = 0; val successes = ArrayList<Int>(); val giveUps = ArrayList<Exception>()
        fun <T> go(stillWanted: () -> Boolean = { true }, work: () -> T, onSuccess: (T) -> Unit = {}) {
            round.start(stillWanted, { attempts += 1; work() }, onSuccess, { giveUps += it }, { finished += 1 })
            while (queued.isNotEmpty()) queued.removeFirst().run()
        }
    }

    @Test fun aSuccessOnTheFirstAttemptIsHandedOverOnceWithNoRetry() {
        val f = Fixture(); f.go(work = { 42 }, onSuccess = { f.successes += it })
        assertEquals(1, f.attempts); assertEquals(listOf(42), f.successes); assertEquals(1, f.finished); assertTrue(f.waits.isEmpty()); assertTrue(f.giveUps.isEmpty())
    }

    @Test fun aFailureIsRetriedAfterShortWaitsAndASuccessEndsTheRound() {
        val f = Fixture(); var calls = 0
        f.go(work = { if (++calls < 3) throw IOException("down") else 7 }, onSuccess = { f.successes += it })
        assertEquals(3, f.attempts); assertEquals(listOf(7), f.successes); assertEquals(1, f.finished); assertTrue(f.giveUps.isEmpty())
        assertEquals(2, f.waits.size); assertTrue(f.waits[0] in 1_000L..2_000L); assertTrue(f.waits[1] in 2_000L..4_000L)
    }

    @Test fun aNetworkThatStaysDownGivesUpAfterTheAttemptsOfOneRoundAndReportsTheLastError() {
        val f = Fixture(); var n = 0
        f.go<Int>(work = { throw IOException("down ${++n}") })
        assertEquals(CheckSchedule.ROUND_ATTEMPTS, f.attempts); assertEquals(1, f.giveUps.size); assertEquals("down 3", f.giveUps[0].message); assertEquals(1, f.finished)
        assertEquals(CheckSchedule.ROUND_ATTEMPTS - 1, f.waits.size)
    }

    @Test fun aFailureThatIsNotTheNetworkIsNotRetried() {
        val f = Fixture(); f.go<Int>(work = { throw IllegalStateException("format changed") })
        assertEquals(1, f.attempts); assertEquals(1, f.giveUps.size); assertEquals(1, f.finished); assertTrue(f.waits.isEmpty())
    }

    @Test fun aRoundThatIsNoLongerWantedEndsQuietlyWithoutAnotherAttemptOrAnError() {
        val f = Fixture(); var wanted = true
        f.go<Int>(stillWanted = { wanted }, work = { wanted = false; throw IOException("down") })
        assertEquals(1, f.attempts); assertTrue("no error is reported for a round nobody wants", f.giveUps.isEmpty()); assertEquals(1, f.finished)
    }

    @Test fun aHandlerThatThrowsIsNotRetriedAsIfTheWorkFailedButTheRoundStillFinishes() {
        val f = Fixture()
        try { f.go(work = { 1 }, onSuccess = { throw IllegalStateException("handler bug") }); fail() } catch (_: IllegalStateException) { }
        assertEquals(1, f.attempts); assertEquals(1, f.finished); assertTrue(f.waits.isEmpty())
    }
}
