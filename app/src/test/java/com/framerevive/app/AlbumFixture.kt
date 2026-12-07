package com.framerevive.app

import java.io.File

/**
 * An album's capture times as written by tools/album_metadata.py: a header, then `takenMs,offsetMs,id,width,height,key,video,addedMs`
 * per photo (older files stop earlier). The ids are not used, so the photos get made-up ones. Used by the tests that run on a real album; see
 * docs/tuning-the-strategy.md.
 */
object AlbumFixture {
    fun parse(lines: List<String>, albumIndex: Int = 0): List<FramePhoto> {
        require(lines.firstOrNull()?.trim()?.startsWith("takenMs,offsetMs") == true) { "Not an album metadata file (expected the header takenMs,offsetMs,id)." }
        return lines.drop(1).filter { it.isNotBlank() }.mapIndexed { i, line ->
            val f = line.trim().split(',')
            // Older files stop after the offset; newer ones carry id, width, height, content key, video flag and added time.
            FramePhoto(if (albumIndex == 0) "r$i" else "a$albumIndex-$i", "u", f[0].toLong(), f[1].toLong(), width = f.getOrNull(3)?.toIntOrNull() ?: 0, height = f.getOrNull(4)?.toIntOrNull() ?: 0,
                key = f.getOrNull(5).orEmpty(), video = f.getOrNull(6) == "1")
        }
    }

    /**
     * The files to play, each with its weight. FRAMEREVIVE_ALBUM_DATES names them, comma separated, each as `file` or
     * `file:weight` (a path is tried as given and then from the project folder, since Gradle runs tests from the app folder);
     * without it, the first of local/album-metadata.csv and the older local/album-dates.csv.
     */
    fun sources(): List<Pair<File, Double>> {
        val named = System.getenv("FRAMEREVIVE_ALBUM_DATES")
            ?: return listOf("../local/album-metadata.csv", "local/album-metadata.csv", "../local/album-dates.csv", "local/album-dates.csv")
                .map(::File).firstOrNull { it.isFile }?.let { listOf(it to 1.0) }.orEmpty()
        return named.split(',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { entry ->
            val cut = entry.lastIndexOf(':')
            val weight = if (cut > 0) entry.substring(cut + 1).toDoubleOrNull() else null
            val path = if (weight != null) entry.substring(0, cut) else entry
            listOf(File(path), File("../$path")).firstOrNull { it.isFile }?.let { it to (weight ?: 1.0) }
        }
    }

    /** The first file of [sources]; what the single-album tests play. */
    fun source(): File? = sources().firstOrNull()?.first

    fun load(): List<FramePhoto>? = source()?.let { parse(it.readLines()) }

    /** Every file of [sources] as an album, in order, named for its file; the ids of later albums are made distinct, as two real albums give a photo different ids. */
    fun loadAlbums(): List<Album> = sources().mapIndexed { i, (file, weight) -> Album(file.nameWithoutExtension, parse(file.readLines(), i), weight) }

    /**
     * The frame's pace, which turns screen time into days. Set FRAMEREVIVE_SECONDS (seconds per photo) and
     * FRAMEREVIVE_AWAKE_HOURS to match your frame: the controls page's "Your album" card shows the photos a day it
     * works out. The defaults are the app's own, 30 seconds and 15 awake hours, 1,800 photos a day.
     */
    fun secondsPerPhoto(): Int = System.getenv("FRAMEREVIVE_SECONDS")?.toIntOrNull()?.takeIf { it > 0 } ?: 30
    fun awakeHours(): Double = System.getenv("FRAMEREVIVE_AWAKE_HOURS")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 15.0
    fun slotsPerDay(): Double = PlaybackEngine.slotsPerDay(secondsPerPhoto(), awakeHours())

    /** Cycle settings as the frame would build them at this pace, so reports match what the frame plans. */
    fun cycleSettings(recency: Recency = Recency.DEFAULT, recentPercent: Int = 50, memoryDays: Int = 14): CycleSettings =
        CycleSettings(PlaybackEngine.roundSizeFor(PlaybackEngine.plannedSlots(secondsPerPhoto(), awakeHours()), recentPercent), memoryDays, recentPercent, recency)
}
