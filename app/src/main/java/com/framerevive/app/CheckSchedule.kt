package com.framerevive.app

import kotlin.random.Random

/**
 * The two-minute size checks (the shared album and the favorites album).
 *
 * A round starts every two minutes whatever happened in the last one. A round that fails is tried again a small number of times, with short, jittered,
 * doubling waits, and each attempt is cut off after a short time, so the whole round is over well before the next one starts. A failing check never
 * makes the next round come later: it is one small request, and a long wait would only delay noticing that the network is back.
 */
object CheckSchedule {
    /** A new round starts this often. */
    const val ROUND_MS = 120_000L
    /** Attempts in one round: the first and up to two retries. */
    const val ROUND_ATTEMPTS = 3
    /** One attempt, with its redirects, must be over in this long. */
    const val ATTEMPT_MS = 20_000L
    private const val RETRY_BASE_MS = 2_000L
    private const val CONNECT_MS = 8_000
    private const val READ_MS = 12_000

    /** The wait before the next attempt after attempt number [attemptsMade] failed with [error], or null when the round should stop: the attempts are used up,
     *  or the failure is not a network problem (a changed page format will not mend itself in a few seconds). The wait is between half of 2 s, 4 s ... and the whole. */
    fun retryWaitMs(attemptsMade: Int, error: Throwable, random: Random = Random.Default): Long? {
        if (attemptsMade >= ROUND_ATTEMPTS || !Backoff.retryable(error)) return null
        val step = RETRY_BASE_MS shl (attemptsMade - 1).coerceIn(0, 10)
        return step / 2 + random.nextLong(step / 2 + 1)
    }

    /** The connect and read timeouts for the next request of an attempt that has [remainingMs] left, or null when its time is up. */
    fun requestTimeouts(remainingMs: Long): Pair<Int, Int>? =
        if (remainingMs <= 0) null else minOf(CONNECT_MS.toLong(), remainingMs).toInt() to minOf(READ_MS.toLong(), remainingMs).toInt()
}
