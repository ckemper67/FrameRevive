package com.framerevive.app

import kotlin.random.Random

/**
 * One pass over a list of things to check, one at a time: [step] gets an item and a `next` to call when it is over, however it ended, and the pass
 * goes on to the following item; [done] runs once after the last. A step that throws, or calls `next` twice, does no harm. No Android types, so a test
 * can run it; the frame uses it for the size checks of the albums and the favorites album, which a slow network must never run side by side.
 */
class SerialPass<T>(private val items: List<T>, private val step: (T, () -> Unit) -> Unit, private val done: () -> Unit) {
    fun start() = advance(0)

    private fun advance(i: Int) {
        if (i >= items.size) { done(); return }
        var called = false
        val next = { if (!called) { called = true; advance(i + 1) } }
        try { step(items[i], next) } catch (_: Exception) { next() }
    }
}

/** When an album is read in full, and what its file is called. */
object AlbumReads {
    /** The most albums the frame plays; every catalog is held in memory on a slow frame. */
    const val MAX_ALBUMS = 5

    const val MIN_WEIGHT = 0.1
    const val MAX_WEIGHT = 10.0

    /** An album's weight as typed on the page: a number from [MIN_WEIGHT] to [MAX_WEIGHT], kept to two decimals; null when it is not one. */
    fun weight(text: String?): Double? = text?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in MIN_WEIGHT..MAX_WEIGHT }?.let { Math.round(it * 100) / 100.0 }

    /** A read is due again this long after the last one even when the size has not changed, which catches a photo swapped for another. */
    const val STALE_MS = 55L * 60L * 1000L

    /**
     * Whether to read an album now. An album never read has no size ([itemCount] below 0), so it is always read, whatever a check says. Otherwise a
     * check that saw another size starts a read, and so does an [olderThanMs] that its last read is past ([syncedAt], 0 when unknown); null asks for
     * size changes only.
     */
    fun wanted(itemCount: Int, syncedAt: Long, observed: Int?, now: Long, olderThanMs: Long?): Boolean =
        itemCount < 0 || (observed != null && observed != itemCount) || (olderThanMs != null && now - syncedAt >= olderThanMs)

    /** A short name for a new album's file that no existing album has. It is never reused for another album, whatever happens to the others. */
    fun newId(existing: Set<String>, random: Random = Random.Default): String {
        val letters = "abcdefghjkmnpqrstuvwxyz23456789"
        while (true) {
            val id = (1..6).map { letters[random.nextInt(letters.length)] }.joinToString("")
            if (id !in existing && id != AlbumStore.LEGACY) return id
        }
    }
}

/**
 * The play history of photos whose album was removed, kept for a while so that taking an album off by mistake and adding it back does not make the
 * frame forget what it showed. [until] is when a photo's history stops being kept. Saved as one `until<TAB>id` line per photo, with no JSON.
 */
class RemovedHistory(private val until: Map<String, Long> = emptyMap()) {
    /** The ids whose history is still kept at [now]. */
    fun kept(now: Long): Set<String> = until.filterValues { it > now }.keys

    fun with(ids: Collection<String>, removedAt: Long): RemovedHistory = RemovedHistory(until + ids.associateWith { removedAt + KEEP_MS })

    fun expired(now: Long): RemovedHistory = RemovedHistory(until.filterValues { it > now })

    fun text(): String = until.entries.joinToString("") { "${it.value}\t${it.key}\n" }

    val size: Int get() = until.size

    companion object {
        const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
        fun parse(text: String): RemovedHistory = RemovedHistory(text.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size == 2) parts[0].toLongOrNull()?.let { parts[1] to it } else null
        }.toMap())
    }
}
