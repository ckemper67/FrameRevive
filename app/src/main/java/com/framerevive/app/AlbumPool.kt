package com.framerevive.app

/** One shared album as the pool sees it: its photos and its [weight], which the drawing will use once it has been tuned (1.0 is a photo like any other). */
class Album(val title: String, val photos: List<FramePhoto>, val weight: Double = 1.0)

/**
 * How much more (or less) often the photos of each album are drawn, by [FramePhoto.source]: 2.0 is twice the rate of a 1.0 album.
 * [now] is the clock the play history uses. When every album has the same weight nothing changes, so a frame with one album, or with
 * albums left at 1.0, draws exactly as before ([active] is false and the deck ignores it).
 *
 * It acts in two places, because a deck works in two ways. A photo never shown is drawn with a chance proportional to its album's
 * weight ([chance], scaled so the heaviest album is 1.0). A photo already shown is due again by its age: the time since it was
 * last shown, multiplied by its album's weight ([due]), so a weight of 4 brings a photo back about four times as soon. Over a long
 * run the rate each photo is shown at is then in proportion to its album's weight.
 */
class AlbumWeights(weights: List<Double>, val now: Long) {
    private val byAlbum = DoubleArray(weights.size) { weights[it].coerceAtLeast(MIN) }
    private val top = byAlbum.maxOrNull() ?: 1.0
    /** False when the weights are all equal: the deck then behaves as if there were none. */
    val active: Boolean = byAlbum.any { it != byAlbum[0] }

    fun of(p: FramePhoto): Double = byAlbum.getOrElse(p.source) { 1.0 }
    /** The chance, from 0 to 1, that a photo never shown is kept when it is picked. */
    fun chance(p: FramePhoto): Double = of(p) / top
    /** Sorts a shown photo: the smaller, the sooner it is due. Equal to [last] when the weight is 1. */
    fun due(p: FramePhoto, last: Long): Double = now - (now - last) * of(p)

    companion object { const val MIN = 0.01 }
}

/**
 * The albums as one pool of photos. A photo in two albums has a different id in each, so without a check it would show
 * twice; photos are matched by content key, Google's identity for an original file, and when a photo has no key by its
 * capture time, but only when exactly one photo already in the pool has that time (a time several share is a burst and
 * hides nothing, so the worst case is a repeat). The earlier album in the list wins, so the result does not depend on
 * which album was read last, and a photo keeps its id and its play history. Videos are left out: the frame shows
 * pictures, and the still frame of a video is a poor one.
 */
object AlbumPool {
    /** The [FramePhoto.source] of a photo that came from the favorites album, which is not one of the albums and has no weight. */
    const val FAVORITE_SOURCE = -1

    /**
     * [photos] is what playback works from, each marked with the position of its album in [FramePhoto.source].
     * [kept] and [hidden] count, per album, the photos in the pool and the photos left out as copies of an earlier album's.
     */
    class Merged(val photos: List<FramePhoto>, val kept: List<Int>, val hidden: List<Int>)

    private fun stills(photos: List<FramePhoto>) = if (photos.any { it.video }) photos.filter { !it.video } else photos

    fun merge(albums: List<Album>): Merged {
        if (albums.isEmpty()) return Merged(emptyList(), emptyList(), emptyList())
        // The usual case, one album: nothing to compare and nothing to copy.
        if (albums.size == 1) return stills(albums[0].photos).let { Merged(it, listOf(it.size), listOf(0)) }
        val out = ArrayList<FramePhoto>(albums.sumOf { it.photos.size })
        val kept = ArrayList<Int>(albums.size); val hidden = ArrayList<Int>(albums.size)
        // What the earlier albums hold. An album is compared against these before it adds its own, so a burst inside one album is left alone.
        val ids = HashSet<String>(); val keys = HashSet<String>(); val times = HashMap<Long, Int>()
        for ((index, album) in albums.withIndex()) {
            val own = stills(album.photos)
            val added = ArrayList<FramePhoto>(own.size)
            for (p in own) {
                val copy = p.id in ids || (p.key.isNotEmpty() && p.key in keys) || (p.key.isEmpty() && p.dated && times[p.takenMs] == 1)
                if (!copy) added += if (p.source == index) p else p.copy(source = index)
            }
            for (p in added) { ids += p.id; if (p.key.isNotEmpty()) keys += p.key; if (p.dated) times.merge(p.takenMs, 1, Int::plus) }
            out += added; kept += added.size; hidden += own.size - added.size
        }
        return Merged(out, kept, hidden)
    }
}
