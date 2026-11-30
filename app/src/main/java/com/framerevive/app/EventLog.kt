package com.framerevive.app

import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * One capped log of what the frame did and why, for the owner to download when something looks wrong.
 *
 * Events are one JSON object per line: {"seq":12,"t":1732900000000,"cat":"slide","type":"shown",...}. Callers only add to an in-memory queue,
 * which costs nothing on the playback path; [flush] appends the queue to a file, and is called by a writer thread, on pause and on a crash.
 * The file is kept in two segments: when the current one passes [segmentBytes] it becomes the previous one and the old previous is deleted,
 * so the log never grows past about twice that.
 */
class EventLog(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val segmentBytes: Long = 128 * 1024,
    /** Called (from the emitting thread) when this many events are waiting, so a writer can flush. */
    private val flushEvery: Int = 30,
    private val onBacklog: () -> Unit = {},
) {
    private val queue = ConcurrentLinkedQueue<String>()
    private val pending = java.util.concurrent.atomic.AtomicInteger()
    private val seq = AtomicLong(0)
    private val current get() = File(dir, "events-current.jsonl")
    private val previous get() = File(dir, "events-previous.jsonl")

    init { dir.mkdirs(); seq.set(lastSeq()) }

    /** Records one event. Values may be text, numbers, booleans or null; anything else is written as its text. */
    fun emit(cat: String, type: String, fields: Map<String, Any?> = emptyMap()) {
        val line = StringBuilder("{\"seq\":").append(seq.incrementAndGet()).append(",\"t\":").append(clock())
            .append(",\"cat\":").append(quote(cat)).append(",\"type\":").append(quote(type))
        for ((name, value) in fields) line.append(',').append(quote(name)).append(':').append(encode(value))
        queue.offer(line.append('}').toString())
        if (pending.incrementAndGet() >= flushEvery) onBacklog()
    }

    /** Appends everything waiting to the current segment and rotates when it is full. Safe to call from any thread. */
    @Synchronized fun flush() {
        if (queue.isEmpty()) return
        val text = StringBuilder()
        while (true) { val line = queue.poll() ?: break; pending.decrementAndGet(); text.append(line).append('\n') }
        try {
            current.appendText(text.toString())
            if (current.length() > segmentBytes) { previous.delete(); current.renameTo(previous) }
        } catch (_: java.io.IOException) { /* a full or unwritable disk loses log lines, never playback */ }
    }

    /** Every recorded event, oldest first, including those still waiting to be written. A line cut off by a crash is left out. */
    @Synchronized fun lines(): List<String> {
        flush()
        return (readLines(previous) + readLines(current))
    }

    /** The newest [count] events of one kind, newest first. */
    fun recent(cat: String, count: Int): List<String> = lines().asReversed().filter { it.contains("\"cat\":${quote(cat)},") }.take(count)

    private fun readLines(file: File): List<String> =
        if (!file.exists()) emptyList() else file.readLines().filter { it.startsWith("{\"seq\":") && it.endsWith("}") }

    private fun lastSeq(): Long = (readLines(current).lastOrNull() ?: readLines(previous).lastOrNull())
        ?.substringAfter("\"seq\":")?.substringBefore(',')?.toLongOrNull() ?: 0L

    companion object {
        @Volatile private var instance: EventLog? = null
        private val writer by lazy { java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "event-log").apply { isDaemon = true } } }

        /** The one log of this process, kept in [filesDir]/log and written by a background thread: every 60 seconds and whenever 30 events wait. */
        fun shared(filesDir: File): EventLog = instance ?: synchronized(this) {
            instance ?: EventLog(File(filesDir, "log"), onBacklog = { writer.execute { instance?.flush() } }).also {
                instance = it
                writer.scheduleWithFixedDelay({ it.flush() }, 60, 60, java.util.concurrent.TimeUnit.SECONDS)
            }
        }

        private fun encode(value: Any?): String = when (value) {
            null -> "null"
            is Boolean -> value.toString()
            is Float -> if (value.isFinite()) value.toString() else "null"
            is Double -> if (value.isFinite()) value.toString() else "null"
            is Number -> value.toString()
            is Map<*, *> -> value.entries.joinToString(",", "{", "}") { quote(it.key.toString()) + ":" + encode(it.value) }
            is Iterable<*> -> value.joinToString(",", "[", "]") { encode(it) }
            is FloatArray -> value.toList().let { encode(it) }
            else -> quote(value.toString())
        }

        /** A JSON string in plain ASCII: quotes, backslashes, control characters and anything outside ASCII are escaped. */
        fun quote(text: String): String {
            val out = StringBuilder("\"")
            for (c in text) when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c.code < 0x20 || c.code > 0x7e -> out.append("\\u").append("%04x".format(c.code))
                else -> out.append(c)
            }
            return out.append('"').toString()
        }
    }
}
