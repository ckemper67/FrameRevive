package com.framerevive.app

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumPassTest {
    @Test fun theItemsAreCheckedOneAtATimeInOrderAndTheEndIsReportedOnce() {
        val log = ArrayList<String>(); val waiting = ArrayList<() -> Unit>()
        var done = 0
        SerialPass(listOf("a", "b", "c"), { item, next -> log += "start $item"; waiting += { log += "end $item"; next() } }, { done++ }).start()
        assertEquals(listOf("start a"), log)
        waiting.removeAt(0)(); assertEquals(listOf("start a", "end a", "start b"), log)
        waiting.removeAt(0)(); waiting.removeAt(0)()
        assertEquals(listOf("start a", "end a", "start b", "end b", "start c", "end c"), log)
        assertEquals(1, done)
    }

    @Test fun aStepThatThrowsOrCallsNextTwiceDoesNotStopOrRepeatThePass() {
        val seen = ArrayList<String>(); var done = 0
        SerialPass(listOf("a", "b", "c"), { item, next -> seen += item; if (item == "a") error("boom"); next(); next() }, { done++ }).start()
        assertEquals(listOf("a", "b", "c"), seen); assertEquals(1, done)
    }

    @Test fun anEmptyPassIsDoneAtOnce() { var done = false; SerialPass(emptyList<String>(), { _, n -> n() }, { done = true }).start(); assertTrue(done) }

    @Test fun anAlbumNeverReadIsAlwaysReadWhateverTheCheckSays() {
        assertTrue(AlbumReads.wanted(-1, 0, null, 1_000, null))
        assertTrue(AlbumReads.wanted(-1, 0, 500, 1_000, null))
        assertTrue("an empty album reports 0, which is a size", !AlbumReads.wanted(0, 0, 0, 1_000, null))
    }

    @Test fun aChangedSizeOrAnAgedReadStartsARead() {
        assertFalse(AlbumReads.wanted(15_500, 100, 15_500, 200, null))
        assertFalse("a check that could not tell the size starts nothing", AlbumReads.wanted(15_500, 100, null, 200, null))
        assertTrue(AlbumReads.wanted(15_500, 100, 15_501, 200, null))
        assertFalse(AlbumReads.wanted(15_500, 100, 15_500, 100 + AlbumReads.STALE_MS - 1, AlbumReads.STALE_MS))
        assertTrue(AlbumReads.wanted(15_500, 100, 15_500, 100 + AlbumReads.STALE_MS, AlbumReads.STALE_MS))
        assertTrue("0 reads every album at once", AlbumReads.wanted(15_500, 100, 15_500, 100, 0))
    }

    @Test fun aWeightIsANumberInRangeKeptToTwoDecimals() {
        assertEquals(1.0, AlbumReads.weight("1")!!, 0.0); assertEquals(4.5, AlbumReads.weight(" 4.5 ")!!, 0.0)
        assertEquals(0.1, AlbumReads.weight("0.1")!!, 0.0); assertEquals(10.0, AlbumReads.weight("10")!!, 0.0)
        assertEquals(2.35, AlbumReads.weight("2.349999")!!, 0.0)
        for (bad in listOf(null, "", "abc", "0", "0.09", "10.01", "-1", "NaN", "Infinity", "1,5")) assertEquals("$bad", null, AlbumReads.weight(bad))
    }

    @Test fun aNewIdIsNeverOneAnAlbumHasAndNeverTheLegacyName() {
        val taken = HashSet<String>(); val random = Random(4)
        repeat(500) { val id = AlbumReads.newId(taken, random); assertTrue(id !in taken); assertTrue(id != AlbumStore.LEGACY); assertTrue(AlbumStore.idOf("album-$id.json") == id); taken += id }
    }

    @Test fun aRemovedAlbumsHistoryIsKeptThirtyDaysThenForgotten() {
        val removedAt = 1_000_000L
        val kept = RemovedHistory().with(listOf("p1", "p2"), removedAt)
        val day = 86_400_000L
        assertEquals(setOf("p1", "p2"), kept.kept(removedAt + 29 * day))
        assertTrue(kept.kept(removedAt + 30 * day).isEmpty())
        assertEquals(0, kept.expired(removedAt + 31 * day).size)
        assertEquals(2, kept.expired(removedAt + 29 * day).size)
    }

    @Test fun theKeptHistoryReadsBackFromItsFileAndBadLinesAreSkipped() {
        val saved = RemovedHistory().with(listOf("a", "b"), 5).text()
        assertEquals(setOf("a", "b"), RemovedHistory.parse(saved).kept(0))
        assertEquals(setOf("x"), RemovedHistory.parse("garbage\n99\tx\nnot-a-number\ty\n\n").kept(0))
    }
}
