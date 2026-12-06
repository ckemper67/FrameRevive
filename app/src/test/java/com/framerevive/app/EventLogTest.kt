package com.framerevive.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EventLogTest {
    @get:Rule val folder = TemporaryFolder()
    private fun log(segment: Long = 128 * 1024, every: Int = 30, onBacklog: () -> Unit = {}) = EventLog(File(folder.root, "log"), clock = { 1000L }, segmentBytes = segment, flushEvery = every, onBacklog = onBacklog)

    @Test fun eventsComeBackOldestFirstWithSequenceNumbersAndTheirFields() {
        val log = log()
        log.emit("slide", "shown", mapOf("mean" to 12.5f, "favorite" to true, "id" to "abc", "scored" to null))
        log.emit("gesture", "next")
        assertEquals(listOf("{\"seq\":1,\"t\":1000,\"cat\":\"slide\",\"type\":\"shown\",\"mean\":12.5,\"favorite\":true,\"id\":\"abc\",\"scored\":null}",
            "{\"seq\":2,\"t\":1000,\"cat\":\"gesture\",\"type\":\"next\"}"), log.lines())
    }

    @Test fun theOnEventHookIsCalledOncePerEventSoTheSharedLogCanFlushWhenThingsGoQuiet() {
        var calls = 0
        val log = EventLog(File(folder.root, "log"), clock = { 1000L }, onEvent = { calls++ })
        log.emit("a", "one"); log.emit("a", "two"); log.emit("a", "three")
        assertEquals(3, calls)
    }

    @Test fun anEventCanCarryTheTimeItHappenedInsteadOfTheTimeItWasWritten() {
        val log = log()
        log.emit("sensor", "proximity", mapOf("value" to 1.0f), at = 990L)
        assertEquals("{\"seq\":1,\"t\":990,\"cat\":\"sensor\",\"type\":\"proximity\",\"value\":1.0}", log.lines().single())
        assertEquals(990L, log.last("sensor", "proximity")!!.t)
    }

    @Test fun textIsEscapedSoTheLogStaysOneJsonObjectPerLineInPlainAscii() {
        val log = log()
        log.emit("error", "x", mapOf("note" to "a \"quote\"\nnew line \\ café"))
        val line = log.lines().single()
        assertEquals(1, line.lines().size); assertTrue(line, line.all { it.code in 0x20..0x7e })
        assertTrue(line, line.contains("a \\\"quote\\\"\\nnew line \\\\ caf\\u00e9"))
    }

    @Test fun theLogSurvivesARestartAndKeepsCounting() {
        val first = log(); first.emit("a", "one"); first.flush()
        val second = log(); second.emit("a", "two")
        val lines = second.lines()
        assertEquals(2, lines.size); assertTrue(lines[1].startsWith("{\"seq\":2,"))
    }

    @Test fun aFullSegmentBecomesThePreviousOneAndTheOldPreviousIsDropped() {
        val log = log(segment = 300)
        for (i in 1..40) { log.emit("a", "e$i", mapOf("pad" to "x".repeat(20))); log.flush() }
        val lines = log.lines()
        assertTrue("the oldest events are gone", lines.first().contains("\"seq\":") && !lines.first().startsWith("{\"seq\":1,"))
        assertTrue(lines.last().contains("\"type\":\"e40\""))
        val total = File(folder.root, "log").listFiles()!!.sumOf { it.length() }
        assertTrue("the log stays within about two segments, was $total", total < 300 * 2 + 200)
        assertEquals("events stay in order", lines.map { Regex("\"seq\":(\\d+)").find(it)!!.groupValues[1].toInt() }.sorted(), lines.map { Regex("\"seq\":(\\d+)").find(it)!!.groupValues[1].toInt() })
    }

    @Test fun aLineCutOffByACrashIsLeftOut() {
        val log = log(); log.emit("a", "whole"); log.flush()
        File(folder.root, "log/events-current.jsonl").appendText("{\"seq\":2,\"t\":1000,\"cat\":\"a\",\"ty")
        assertEquals(1, log.lines().size)
        assertEquals("the next event continues after the last whole one", 2L, log().also { it.emit("a", "next") }.lines().last().substringAfter("\"seq\":").substringBefore(',').toLong())
    }

    @Test fun theWriterIsToldWhenEnoughEventsWaitAndNothingIsWrittenUntilItFlushes() {
        var told = 0
        val log = log(every = 3, onBacklog = { told++ })
        log.emit("a", "1"); log.emit("a", "2")
        assertEquals(0, told); assertFalse(File(folder.root, "log/events-current.jsonl").exists())
        log.emit("a", "3"); assertEquals(1, told)
        log.flush(); assertEquals(3, File(folder.root, "log/events-current.jsonl").readLines().size)
    }

    @Test fun recentGivesTheNewestEventsOfOneKindNewestFirst() {
        val log = log()
        log.emit("api", "a"); log.emit("slide", "s"); log.emit("api", "b"); log.emit("api", "c")
        assertEquals(listOf("c", "b"), log.recent("api", 2).map { it.substringAfter("\"type\":\"").substringBefore('"') })
    }

    @Test fun manyThreadsCanEmitWithoutLosingOrDuplicatingEvents() {
        val log = log()
        val threads = (1..4).map { t -> Thread { repeat(200) { log.emit("a", "t$t") } } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        val seqs = log.lines().map { Regex("\"seq\":(\\d+)").find(it)!!.groupValues[1].toInt() }
        assertEquals((1..800).toList(), seqs.sorted())
    }

    @Test fun listsAndMapsAreWrittenAsJson() {
        val log = log()
        log.emit("slide", "shown", mapOf("photos" to listOf(mapOf("id" to "a", "mean" to 12.5f), mapOf("id" to "b", "mean" to null)), "tags" to listOf("x")))
        assertTrue(log.lines().single(), log.lines().single().endsWith("\"photos\":[{\"id\":\"a\",\"mean\":12.5},{\"id\":\"b\",\"mean\":null}],\"tags\":[\"x\"]}"))
    }

    @Test fun theNewestEventOfEachKindIsKeptAndItsFieldsReadBack() {
        val log = log()
        log.emit("sync", "error", mapOf("message" to "old"))
        log.emit("sync", "error", mapOf("message" to "HTTP 500: a \"quote\"\nline \\ caf\u00e9", "count" to 42))
        log.emit("gesture", "wave", mapOf("action" to "next"))
        val error = log.last("sync", "error")!!
        assertEquals("HTTP 500: a \"quote\"\nline \\ caf\u00e9", error.text("message"))
        assertEquals(42L, error.number("count")); assertEquals(2L, error.seq); assertEquals(1000L, error.t)
        assertEquals("next", log.last("gesture", "wave")!!.text("action"))
        assertNull(log.last("sync", "ok")); assertNull(error.text("missing")); assertNull(error.text("count"))
    }

    @Test fun theNewestEventsAreStillKnownAfterARestartAndOnlyTheNewestWins() {
        val first = log(); first.emit("sync", "error", mapOf("message" to "before")); first.emit("sync", "ok"); first.emit("sync", "error", mapOf("message" to "after")); first.flush()
        val second = log()
        assertEquals("after", second.last("sync", "error")!!.text("message"))
        assertTrue(second.last("sync", "ok")!!.seq < second.last("sync", "error")!!.seq)
        second.emit("sync", "ok")
        assertTrue(second.last("sync", "ok")!!.seq > second.last("sync", "error")!!.seq)
    }
}
