package com.framerevive.app

import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class CheckScheduleTest {
    @Test fun aFailedAttemptIsRetriedAShortWhileLaterAFewTimesAndThenTheRoundStops() {
        val random = Random(3)
        repeat(100) {
            assertTrue(CheckSchedule.retryWaitMs(1, IOException("x"), random)!! in 1_000L..2_000L)
            assertTrue(CheckSchedule.retryWaitMs(2, SocketTimeoutException("x"), random)!! in 2_000L..4_000L)
        }
        assertNull("the third attempt was the last", CheckSchedule.retryWaitMs(3, IOException("x")))
        assertEquals(3, CheckSchedule.ROUND_ATTEMPTS)
    }

    @Test fun aFailureThatIsNotTheNetworkIsNotRetriedInTheRound() {
        assertNull(CheckSchedule.retryWaitMs(1, IllegalStateException("Shared album page format changed.")))
        assertNull(CheckSchedule.retryWaitMs(1, IllegalArgumentException("Use a Google Photos shared album link.")))
    }

    @Test fun theRetriesAreJitteredSoFramesThatFailTogetherDoNotRetryTogether() {
        val spread = (1..50).map { CheckSchedule.retryWaitMs(1, IOException("x"), Random(it)) }.toSet()
        assertTrue(spread.size > 10)
    }

    @Test fun aWholeRoundEvenInTheWorstCaseIsOverBeforeTheNextOneStarts() {
        val worstRetryWaits = (1 until CheckSchedule.ROUND_ATTEMPTS).sumOf { 2_000L shl (it - 1) }
        val worstRound = CheckSchedule.ROUND_ATTEMPTS * CheckSchedule.ATTEMPT_MS + worstRetryWaits
        assertTrue("worst round $worstRound ms against a ${CheckSchedule.ROUND_MS} ms cadence", worstRound < CheckSchedule.ROUND_MS)
        assertEquals("rounds do not stretch when checks fail: the cadence is a constant", 120_000L, CheckSchedule.ROUND_MS)
    }

    @Test fun anAttemptGetsShortTimeoutsAndNeverMoreThanTheTimeItHasLeft() {
        assertEquals(8_000 to 12_000, CheckSchedule.requestTimeouts(CheckSchedule.ATTEMPT_MS))
        assertEquals("near the end the timeouts shrink to what is left", 5_000 to 5_000, CheckSchedule.requestTimeouts(5_000))
        assertNull("when the time is up there is no next request", CheckSchedule.requestTimeouts(0)); assertNull(CheckSchedule.requestTimeouts(-1))
    }
}
