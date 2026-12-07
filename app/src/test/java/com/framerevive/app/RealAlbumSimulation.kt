package com.framerevive.app

import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the real selection pipeline over an album's capture times, so a maintainer can see how a strategy treats
 * days (how many it reaches, how much a big day takes) on a real album's shape. The times come from
 * `tools/album_metadata.py`: one `takenMs,offsetMs,id` line per photo, no addresses. See
 * docs/tuning-the-strategy.md. Without that file the report is skipped.
 */
class RealAlbumSimulation {
    private val dayMs = 86_400_000L
    /** Photos a day at the frame's pace (FRAMEREVIVE_SECONDS and FRAMEREVIVE_AWAKE_HOURS; default 1,800 a day). */
    private val slotsPerDay get() = AlbumFixture.slotsPerDay()

    private fun dayOf(p: FramePhoto) = Math.floorDiv(p.takenMs + p.offsetMs, dayMs)

    /** One strategy over [cycles] rounds; returns a line per checkpoint. */
    private fun report(photos: List<FramePhoto>, today: LocalDate, settings: CycleSettings, label: String,
                       checkpoints: List<Int>, bigDay: Int = 20, recentMonths: Long = 6, seed: Int = 7,
                       /** The albums' names when [photos] is a pool of several (see [AlbumPool]); each checkpoint then also gets a line per album. */
                       albumNames: List<String> = emptyList(),
                       /** One weight per album, in the order of [albumNames]; see [AlbumWeights]. */
                       albumWeights: List<Double>? = null): List<String> {
        val perDay = photos.filter { it.dated }.groupingBy(::dayOf).eachCount()
        val recentFrom = today.minusMonths(recentMonths).toEpochDay()
        val byRecency = photos.sortedByDescending { it.takenMs }
        val seasonal = PhotoSelection.seasonal(photos, today, settings.memoryDays)
        val history = HashMap<String, PlayRecord>()
        val random = Random(seed)
        val shownPhotos = HashSet<String>(); val shownDays = HashSet<Long>()
        var slots = 0; var bigSlots = 0; var recentSlots = 0; var clock = 0L; var heldTotal = 0
        val shown = ArrayList<FramePhoto>()
        val lines = ArrayList<String>()
        // Photos the deck chose and the burst and near-duplicate thinning then left out, per album: they were not shown and are not recorded as shown.
        val sourceOf = photos.associate { it.id to it.source }
        val chosen = IntArray(albumNames.size.coerceAtLeast(1)); val thinned = IntArray(albumNames.size.coerceAtLeast(1))
        for (cycle in 1..checkpoints.max()) {
            val built = PlaybackEngine.buildCycle(photos, today, settings, history, byRecency, seasonal, emptyMap(), { null }, emptySet(), random, albums = albumWeights?.let { AlbumWeights(it, clock) })
            val round = built.playlist
            for (p in round) chosen[p.source]++
            for (id in built.excluded) sourceOf[id]?.let { chosen[it]++; thinned[it]++ }
            heldTotal += built.burstHeld
            assertEquals("a round never repeats a photo", round.size, round.map { it.id }.distinct().size)
            for (p in round) {
                shownPhotos += p.id; shownDays += dayOf(p); shown += p
                if ((perDay[dayOf(p)] ?: 0) >= bigDay) bigSlots++
                if (p.dated && dayOf(p) >= recentFrom) recentSlots++
                PhotoDeck.recorded(history, listOf(p.id), clock); clock += 30_000; slots++
            }
            if (cycle in checkpoints) lines += ("real album $label after $cycle rounds (%d slots, about %.1f days of display): photos shown %.0f%%, days reached %.0f%%, slots on days with %d+ photos %.0f%%, " +
                "slots from the last %d months %.0f%%, shown photos with a twin (another shown the same display day within 2 minutes of capture) %.1f%%, burst frames held back per round %.1f, plan after thinning %.0f slots a round, thinning left out %.0f%% of what the deck chose").format(
                slots, slots / slotsPerDay, 100.0 * shownPhotos.size / photos.size,
                100.0 * shownDays.size / perDay.size.coerceAtLeast(1), bigDay, 100.0 * bigSlots / slots, recentMonths, 100.0 * recentSlots / slots,
                100.0 * twinShare(shown), heldTotal.toDouble() / cycle, slots.toDouble() / cycle, 100.0 * thinned.sum() / chosen.sum().coerceAtLeast(1))
            if (cycle in checkpoints && albumNames.size > 1) lines += albumLines(photos, shown, albumNames, cycle, chosen, thinned)
        }
        return lines
    }

    /** One line per album: its share of the pool and of the slots shown so far, and how much of it was reached, in photos and in days. */
    private fun albumLines(pool: List<FramePhoto>, shown: List<FramePhoto>, names: List<String>, cycle: Int, chosen: IntArray, thinned: IntArray): List<String> = names.indices.map { i ->
        val own = pool.filter { it.source == i }; val played = shown.filter { it.source == i }
        val days = own.filter { it.dated }.map(::dayOf).toSet()
        "  after $cycle rounds, album %s: %d photos (%.1f%% of the pool) got %.1f%% of the slots; photos shown %.0f%%, days reached %.0f%%, slots per photo %.2f, thinning left out %.0f%% of the %d the deck chose".format(
            names[i], own.size, 100.0 * own.size / pool.size.coerceAtLeast(1), 100.0 * played.size / shown.size.coerceAtLeast(1),
            100.0 * played.map { it.id }.toSet().size / own.size.coerceAtLeast(1), 100.0 * played.filter { it.dated }.map(::dayOf).toSet().size / days.size.coerceAtLeast(1),
            played.size.toDouble() / own.size.coerceAtLeast(1), 100.0 * thinned[i] / chosen[i].coerceAtLeast(1), chosen[i])
    }

    /** Share of shown photos that have another shown photo, in the same display day, captured within two minutes of it. */
    private fun twinShare(shown: List<FramePhoto>): Double {
        if (shown.isEmpty()) return 0.0
        val perDay = slotsPerDay.toInt().coerceAtLeast(1)
        var twins = 0
        for (chunk in shown.chunked(perDay)) {
            val times = chunk.map { it.takenMs }.sorted()
            val twin = BooleanArray(times.size)
            for (i in 1 until times.size) if (times[i] - times[i - 1] <= 120_000L) { twin[i] = true; twin[i - 1] = true }
            twins += twin.count { it }
        }
        return twins.toDouble() / shown.size
    }

    private fun albumLine(photos: List<FramePhoto>, bigDay: Int = 20): String {
        val perDay = photos.filter { it.dated }.groupingBy(::dayOf).eachCount()
        val big = perDay.values.filter { it >= bigDay }
        return "real album: %d photos on %d days; days with %d+ photos: %d (%.0f%% of days) hold %.0f%% of the photos".format(
            photos.size, perDay.size, bigDay, big.size, 100.0 * big.size / perDay.size.coerceAtLeast(1), 100.0 * big.sum() / photos.size.coerceAtLeast(1))
    }

    @Test fun theScriptsFileFormatIsParsed() {
        val photos = AlbumFixture.parse(listOf("takenMs,offsetMs", "1000,0", "", "2000,3600000"))
        assertEquals(listOf(1000L, 2000L), photos.map { it.takenMs })
        assertEquals(3_600_000L, photos[1].offsetMs)
        assertEquals(2, photos.map { it.id }.distinct().size)
    }

    @Test fun aFileInAnotherFormatIsRefused() {
        val refused = runCatching { AlbumFixture.parse(listOf("id,url", "1,2")) }
        assertTrue(refused.isFailure)
    }

    @Test fun theReportRunsOnAnyAlbumAndFindsWhatItShouldOnASmallOne() {
        // A made-up album: 1,500 photos over 400 days, one 120-photo day. Exercises the same code the real report uses.
        val today = LocalDate.of(2026, 11, 22)
        val random = Random(1)
        val photos = (0 until 1380).map { FramePhoto("s$it", "u", (today.toEpochDay() - random.nextLong(0, 400)) * dayMs + 12 * 3_600_000L) } +
            (0 until 120).map { FramePhoto("b$it", "u", (today.toEpochDay() - 200) * dayMs + it * 60_000L) }
        val lines = report(photos, today, CycleSettings(roundSize = 100, recentPercent = 100), "small", listOf(2, 5))
        assertEquals(2, lines.size)
        assertTrue(lines.first(), lines.first().contains("days reached"))
        assertTrue(albumLine(photos).contains("1500 photos"))
    }

    /** A mix of shapes like a phone album: mostly landscape, a third portrait, a few squares. */
    private fun shapeOf(p: FramePhoto) = when (p.id.hashCode().mod(20)) {
        in 0..11 -> CollageLayout.Size(1200, 800)
        in 12..18 -> CollageLayout.Size(800, 1200)
        else -> CollageLayout.Size(1000, 1000)
    }

    /**
     * Plays [draws] collages from one source of candidates, as the frame would: each aims for four photos and settles for
     * fewer when four do not tile, each draw avoids the previous collage's day and counts as shown, and the shape
     * fitting picks the combination. Returns one line.
     */
    private fun collageReport(label: String, photos: List<FramePhoto>, draws: Int, lookahead: Int = CollageSelection.LOOKAHEAD,
                              candidates: (SlideContext, SlideQueue, Set<java.time.LocalDate>) -> List<FramePhoto>): String {
        val history = HashMap<String, PlayRecord>()
        val queue = SlideChooser().apply { load(emptyList(), emptySet()) }
        val all = photos.map { it.id }.toSet()
        var lastDay: java.time.LocalDate? = null
        val spans = ArrayList<Double>(); var chooseNanos = 0L
        val sizes = IntArray(5); var made = 0; var twins = 0; var tiledCount = 0
        for (draw in 0 until draws) {
            val ctx = SlideContext(photos, all, { true }, ::shapeOf, { true }, emptyMap(), 1920, 1080, true, 20, setOf("day"), false, history)
            val pool = candidates(ctx, queue, setOfNotNull(lastDay))
            val started = System.nanoTime()
            val tiled = CollageSelection.choose(4, 1920, 1080, pool, ::shapeOf, { true }, emptySet(), lookahead = lookahead)
            chooseNanos += System.nanoTime() - started
            // As the frame does: when nothing tiles within the crop limit, the first candidates are shown whole.
            val chosen = if (tiled.size >= 2) tiled else (4 downTo 2).firstNotNullOfOrNull { n -> pool.take(n).takeIf { it.size == n } } ?: continue
            made++; sizes[chosen.size]++
            if (tiled.size >= 2) tiledCount++
            val times = chosen.map { it.takenMs }.sorted()
            spans += (times.last() - times.first()) / 60_000.0
            if (times.zipWithNext().any { (a, b) -> b - a < Bursts.MIN_SEPARATION_MS }) twins++
            lastDay = chosen.first().date()
            for (p in chosen) history[p.id] = PlayRecord(draw.toLong() + 1, 1)
        }
        if (made == 0) return "collage theme $label: none could be made"
        return ("collage theme %s (%d draws): made %d%%, tiled within the crop limit %d%%, photos 4/3/2: %d%%/%d%%/%d%%, median span %.0f min, " +
            "twins %.0f%%, fitting %.2f ms a collage").format(label, draws, 100 * made / draws, 100 * tiledCount / made,
            100 * sizes[4] / made, 100 * sizes[3] / made, 100 * sizes[2] / made, spans.sorted()[spans.size / 2], 100.0 * twins / made, chooseNanos / 1e6 / draws)
    }

    /**
     * Plays real plans on a portrait frame with Show Pair on, using the album's own sizes, and reports what happened to the
     * landscape photos: shown in a pair, shown alone (only as a last resort), or left out of the cycle for want of a partner.
     * Every photo counts as downloaded, so this is the most the rule can do; the frame's downloads can only lower it.
     */
    @Test fun orientationReport() {
        val photos = AlbumFixture.load()
        assumeTrue("no album metadata file with sizes; run tools/album_metadata.py (see docs/tuning-the-strategy.md)", photos != null && photos.any { it.sized })
        photos!!
        val frameW = 1200; val frameH = 1920
        val today = LocalDate.now(); val settings = AlbumFixture.cycleSettings().copy(frameWidth = frameW, frameHeight = frameH)
        val byRecency = photos.sortedByDescending { it.takenMs }
        val seasonal = PhotoSelection.seasonal(photos, today, settings.memoryDays)
        val all = photos.map { it.id }.toSet(); val byId = photos.associateBy { it.id }
        val history = HashMap<String, PlayRecord>(); val random = Random(5)
        var planned = 0; var slides = 0; var pairs = 0; var wrongAlone = 0; var rightAlone = 0; var shownLandscape = 0; var inPairs = 0
        var plannedLandscape = 0; var clock = 0L
        for (plan in 1..8) {
            val round = PlaybackEngine.buildCycle(photos, today, settings, history, byRecency, seasonal, emptyMap(), { null }, emptySet(), random).playlist
            planned += round.size; plannedLandscape += round.count { it.landscape }
            val chooser = SlideChooser(Random(plan)).apply { load(round, emptySet()) }
            var last: FrameSlide? = null
            while (true) {
                val ctx = SlideContext(photos, all, { true }, { null }, { true }, emptyMap(), frameW, frameH, false, 20, setOf("day"), true, history)
                val slide = chooser.next(ctx, last) ?: break
                slides++; last = slide
                if (slide.mode == SlideMode.PAIR) { pairs++; inPairs += slide.photos.size } else {
                    val p = slide.photos.single()
                    if (p.landscape) wrongAlone++ else rightAlone++
                }
                shownLandscape += slide.photos.count { byId.getValue(it.id).landscape }
                chooser.claim(slide.photos.map { it.id }, history, clock); clock += 30_000
            }
        }
        val shown = rightAlone + wrongAlone + inPairs
        println(("orientation on a %dx%d portrait frame, pairs on, 8 plans: %d photos planned (%.0f%% landscape), %d shown in %d slides; " +
            "pairs %d (%d photos), portrait singles %d, landscape shown alone %d, landscape photos planned but left out %d (%.1f%% of the landscape planned)").format(
            frameW, frameH, planned, 100.0 * plannedLandscape / planned, shown, slides, pairs, inPairs, rightAlone, wrongAlone,
            plannedLandscape - shownLandscape, 100.0 * (plannedLandscape - shownLandscape) / plannedLandscape.coerceAtLeast(1)))
        assertEquals("every photo was either shown or left out", planned, shown + (planned - shown))
    }

    @Test fun collageThemeReport() {
        val photos = AlbumFixture.load()
        assumeTrue("no album dates file; run tools/album_metadata.py (see docs/tuning-the-strategy.md)", photos != null)
        println(collageReport("old same-day pool, 6 candidates", photos!!, 300, lookahead = 6) { ctx, queue, avoidDays ->
            CollageThemeSelection.bestDay(ctx.photos, 4, ctx.cachedIds, queue.ineligible(emptySet()), avoidDays, seen = ctx.seen) })
        for (lookahead in listOf(6, 8, 10, 12)) for (theme in CollageThemes.all)
            println(collageReport("${theme.label}, ${lookahead} candidates", photos, 300, lookahead) { ctx, queue, avoidDays ->
                theme.candidates(ctx, queue, 4, emptySet(), avoidDays.firstOrNull()) })
    }

    /**
     * Stand-in favorites on the real album, since it has none: [count] photos chosen [how]. Plays [plans] plans at the
     * frame's pace and reports what the share does, so the setting can be judged before the owner has any stars.
     */
    private fun favoritesReport(photos: List<FramePhoto>, count: Int, how: String, percent: Int, plans: Int = 12, seed: Int = 11): String {
        val today = LocalDate.now()
        val settings = AlbumFixture.cycleSettings().copy(favoritePercent = percent)
        val pick = Random(seed)
        val dated = photos.filter { it.dated }
        val favorites: Set<String> = when (how) {
            "random" -> dated.shuffled(pick).take(count)
            "recent three years" -> dated.filter { dayOf(it) >= today.minusYears(3).toEpochDay() }.shuffled(pick).take(count)
            else -> {   // a few big days
                val days = dated.groupBy(::dayOf).entries.sortedByDescending { it.value.size }.take(5)
                days.flatMap { it.value }.shuffled(pick).take(count)
            }
        }.map { it.id }.toSet()
        val byRecency = photos.sortedByDescending { it.takenMs }
        val seasonal = PhotoSelection.seasonal(photos, today, settings.memoryDays)
        val seasonalIds = seasonal.map { it.id }.toSet()
        val recentFrom = today.minusMonths(6).toEpochDay()
        val history = HashMap<String, PlayRecord>(); val random = Random(seed)
        val lastShown = HashMap<String, Double>(); val returns = ArrayList<Double>()
        var slots = 0; var fav = 0; var backToBack = 0; var memory = 0; var recent = 0; var clock = 0L
        var favTwins = 0; val shown = ArrayList<FramePhoto>()
        for (plan in 1..plans) {
            val built = PlaybackEngine.buildCycle(photos, today, settings, history, byRecency, seasonal, emptyMap(), { null }, emptySet(), random, favorites = favorites)
            val round = built.playlist
            assertEquals("a plan never repeats a photo", round.size, round.map { it.id }.distinct().size)
            var previousFavorite = false
            for (p in round) {
                val isFavorite = p.id in favorites
                if (isFavorite) {
                    fav++; if (previousFavorite) backToBack++
                    val day = slots / slotsPerDay
                    lastShown[p.id]?.let { returns += day - it }; lastShown[p.id] = day
                }
                previousFavorite = isFavorite
                if (p.id in seasonalIds) memory++
                if (p.dated && dayOf(p) >= recentFrom) recent++
                PhotoDeck.recorded(history, listOf(p.id), clock); clock += 30_000; slots++; shown += p
            }
        }
        val perDay = slotsPerDay.toInt().coerceAtLeast(1)
        for (chunk in shown.chunked(perDay)) {
            val times = chunk.map { it.takenMs }
            for (p in chunk) if (p.id in favorites && times.count { kotlin.math.abs(it - p.takenMs) < Bursts.MIN_SEPARATION_MS } > 1) favTwins++
        }
        val days = slots / slotsPerDay
        return ("favorites %s x %d at %d%%: %.1f a day (share %.1f%%), median return %s days, back to back %d, favorites with a twin on the same day %.1f%%, " +
            "slots from the last 6 months %.0f%%, memories %.0f%%").format(how, count, percent, fav / days, 100.0 * fav / slots,
            if (returns.isEmpty()) "n/a" else "%.1f".format(returns.sorted()[returns.size / 2]), backToBack,
            100.0 * favTwins / fav.coerceAtLeast(1), 100.0 * recent / slots, 100.0 * memory / slots)
    }

    @Test fun favoritesReport() {
        val photos = AlbumFixture.load()
        assumeTrue("no album dates file; run tools/album_metadata.py (see docs/tuning-the-strategy.md)", photos != null)
        println(favoritesReport(photos!!, 0, "random", 0))
        for (percent in listOf(5, 10)) for (how in listOf("random", "recent three years", "a few big days")) for (n in listOf(50, 200, 500))
            println(favoritesReport(photos, n, how, percent))
    }

    /**
     * The albums named by FRAMEREVIVE_ALBUM_DATES (two or more, comma separated) played as one pool, merged as the frame will merge them.
     * Reports the pool and, for each album, what share of the slots it gets against its share of the photos.
     */
    @Test fun multiAlbumReport() {
        val albums = AlbumFixture.loadAlbums()
        assumeTrue("name two or more album files in FRAMEREVIVE_ALBUM_DATES (see docs/albums-plan.md)", albums.size >= 2)
        val merged = AlbumPool.merge(albums)
        for ((i, album) in albums.withIndex()) println("album %s: %d photos, %d in the pool, %d left out as copies of an earlier album's".format(album.title, album.photos.size, merged.kept[i], merged.hidden[i]))
        println(albumLine(merged.photos))
        val names = albums.map { "%s x%.1f".format(it.title, it.weight) }
        // FRAMEREVIVE_TODAY (2027-08-23, say) plays the same pool on another date, which decides what counts as a memory and as recent.
        val today = System.getenv("FRAMEREVIVE_TODAY")?.let(LocalDate::parse) ?: LocalDate.now()
        val checkpoints = checkpoints()
        println("playing as of $today")
        for (line in report(merged.photos, today, AlbumFixture.cycleSettings(), "pool of ${names.size} albums", checkpoints, albumNames = names, albumWeights = albums.map { it.weight })) println(line)
    }

    @Test fun theMultiAlbumReportSplitsTheSlotsBetweenTheAlbums() {
        // Made-up albums: 1,200 photos over 300 days, and a small one of 200 on 20 days, a few of them copies (same content key) of the first's.
        val today = LocalDate.of(2026, 11, 22); val random = Random(3)
        val big = (0 until 1200).map { FramePhoto("s$it", "u", (today.toEpochDay() - random.nextLong(0, 300)) * dayMs + 12 * 3_600_000L, key = "k$it") }
        val small = (0 until 200).map { FramePhoto("a1-$it", "u", (today.toEpochDay() - 40 - it / 10) * dayMs + (it % 10) * 600_000L, key = if (it < 5) "k$it" else "c$it") }
        val merged = AlbumPool.merge(listOf(Album("big", big), Album("small", small)))
        assertEquals(listOf(5), merged.hidden.drop(1))
        val lines = report(merged.photos, today, CycleSettings(roundSize = 100, recentPercent = 100), "pool", listOf(3), albumNames = listOf("big", "small"))
        val perAlbum = lines.filter { it.contains("rounds, album ") }
        assertEquals(2, perAlbum.size)
        val slotShares = perAlbum.map { Regex("got ([0-9.]+)% of the slots").find(it)!!.groupValues[1].toDouble() }
        assertEquals("every slot belongs to one album", 100.0, slotShares.sum(), 0.2)
        assertTrue(perAlbum[1], perAlbum[1].contains("195 photos"))
    }

    /** Rounds at which a report prints: FRAMEREVIVE_CHECKPOINTS (60,150,300, say), or 1, 5, 10 and 20. 20 rounds is about 25 days at 240 s a photo; a full pass of the album takes about 80 days. */
    private fun checkpoints() = System.getenv("FRAMEREVIVE_CHECKPOINTS")?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.isNotEmpty() } ?: listOf(1, 5, 10, 20)

    @Test fun realAlbumReport() {
        val photos = AlbumFixture.load()
        assumeTrue("no album dates file; run tools/album_metadata.py (see docs/tuning-the-strategy.md)", photos != null)
        val today = LocalDate.now()
        println(albumLine(photos!!))
        for (recency in Recency.entries) {
            for (line in report(photos, today, AlbumFixture.cycleSettings(recency), "favor-newer=${recency.id}", checkpoints())) println(line)
        }
    }
}
