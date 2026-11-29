package com.framerevive.app

import kotlin.random.Random

/**
 * One round of a check that runs on a fixed cadence: the work on the network thread, a failed attempt retried a few times after short waits (see
 * [CheckSchedule]), and the caller told once at the end. A failure that is not a network problem is not retried. Nothing here knows about Android:
 * [network] runs a job on the network thread and [later] runs one after a delay on the main thread, so a test can supply both.
 */
class CheckRound(
    private val network: (Runnable) -> Unit,
    private val later: (Long, Runnable) -> Unit,
    private val random: Random = Random.Default,
) {
    /**
     * Runs [work] and hands its result to [onSuccess]. When it throws, [onGiveUp] gets the last error once the attempts are used up or the error is not a
     * network problem. A retry first asks [stillWanted] (the frame may have closed, gone to sleep or changed album); if not, the round ends quietly.
     * [finished] runs exactly once, last, however the round ends.
     */
    fun <T> start(stillWanted: () -> Boolean, work: () -> T, onSuccess: (T) -> Unit, onGiveUp: (Exception) -> Unit, finished: () -> Unit, attempt: Int = 1) {
        network(Runnable {
            val result = try { work() } catch (e: Exception) {
                val wait = CheckSchedule.retryWaitMs(attempt, e, random)
                if (wait == null) { try { onGiveUp(e) } finally { finished() } }
                else later(wait, Runnable { if (stillWanted()) start(stillWanted, work, onSuccess, onGiveUp, finished, attempt + 1) else finished() })
                return@Runnable
            }
            try { onSuccess(result) } finally { finished() }
        })
    }
}
