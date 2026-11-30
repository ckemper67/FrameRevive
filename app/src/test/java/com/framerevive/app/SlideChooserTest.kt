package com.framerevive.app

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlideChooserTest {
    private val day = 86_400_000L
    private val landscape = CollageLayout.Size(1200, 800)
    private val portrait = CollageLayout.Size(800, 1200)

    /** One photo per day, plus six on one date: a same-day collage has something to draw from. */
    private val singles = (0 until 20).map { FramePhoto("s$it", "u", (20_000L + it) * day + 3_600_000L) }
    private val group = (0 until 6).map { FramePhoto("d$it", "u", 21_000L * day + it * 3_600_000L) }

    private fun context(photos: List<FramePhoto> = singles + group, cached: Set<String> = photos.map { it.id }.toSet(),
                        collages: Boolean = true, pairs: Boolean = false, usable: Boolean = true,
                        size: (FramePhoto) -> CollageLayout.Size? = { landscape }, themes: Set<String> = setOf("day")) =
        SlideContext(photos, cached, { it.id in cached }, size, { usable }, emptyMap(), 1920, 1080,
            collages, 5, themes, pairs)

    private fun chooser(playlist: List<FramePhoto>) = SlideChooser(Random(1)).apply { load(playlist, playlist.map { it.id }.toSet()) }

    private fun SlideChooser.showSingles(n: Int) = repeat(n) { cadence.displayed(false) }

    private fun replayContext(saved: List<SavedCollage>, percent: Int, photos: List<FramePhoto> = singles + group) =
        SlideContext(photos, photos.map { it.id }.toSet(), { true }, { landscape }, { true }, emptyMap(), 1920, 1080,
            true, 5, setOf("day"), false, saved = saved, favoritePercent = percent, random = Random(3))
    private val savedPair = SavedCollage("a1", 1L, 0L, listOf("s2", "s3"))

    @Test fun aSavedCollageComesBackWhenTheFavoritesShareAllowsIt() {
        val chooser = chooser(singles + group)
        chooser.showSingles(5)
        val ctx = replayContext(listOf(savedPair), 200)
        val ready = chooser.preloadPlan(ctx, 3).map { it.id }
        assertTrue("its photos are planned for download", ready.containsAll(savedPair.photoIds))
        val slide = chooser.next(ctx, null)!!
        assertEquals(SlideMode.COLLAGE, slide.mode)
        assertEquals(savedPair.photoIds.toSet(), slide.photos.map { it.id }.toSet())
    }

    @Test fun noReplayWhenFavoritesAreOffOrAPhotoIsGoneFromTheAlbum() {
        for ((saved, percent, photos) in listOf(
            Triple(savedPair, 0, singles + group),
            Triple(savedPair, 200, (singles + group).filter { it.id != "s3" }))) {
            val chooser = chooser(photos)
            chooser.showSingles(5)
            val ctx = replayContext(listOf(saved), percent, photos)
            chooser.preloadPlan(ctx, 3)
            val slide = chooser.next(ctx, null)!!
            assertTrue("a day's collage is shown instead", slide.photos.all { it.id.startsWith("d") })
        }
    }

    @Test fun theSavedCollageShownLongestAgoReplaysFirst() {
        val older = SavedCollage("b2", 2L, 500L, listOf("s6", "s7"))
        val chooser = chooser(singles + group)
        chooser.showSingles(5)
        val ctx = replayContext(listOf(older, savedPair.copy(lastShownMs = 900L)), 200)
        chooser.preloadPlan(ctx, 3)
        assertEquals(older.photoIds.toSet(), chooser.next(ctx, null)!!.photos.map { it.id }.toSet())
    }

    @Test fun emptyQueueGivesNoSlide() {
        assertEquals(null, chooser(emptyList()).next(context(), null))
    }

    @Test fun singlesPlayInQueueOrderWhenNothingElseIsOn() {
        val chooser = chooser(singles)
        val shown = (1..3).map { chooser.next(context(collages = false), null)!! }
        assertEquals(listOf("s0", "s1", "s2"), shown.map { it.photos.single().id })
        assertEquals(3, chooser.index)
    }

    @Test fun aCollageFallsDueAfterTheCadenceAndTakesOneDate() {
        val chooser = chooser(singles + group)
        chooser.showSingles(5)
        val slide = chooser.next(context(), null)!!
        assertEquals(SlideMode.COLLAGE, slide.mode)
        assertEquals("a same-day collage has one capture date", 1, slide.photos.map { it.date() }.distinct().size)
        assertTrue(slide.photos.all { it.id.startsWith("d") })
        assertTrue("its photos leave the queue so they do not replay", chooser.playlist.none { p -> slide.photos.any { it.id == p.id } })
        assertEquals("day", chooser.lastCollageTheme)
        assertEquals(slide.photos.first().date(), chooser.lastCollageDay)
    }

    @Test fun noCollageBeforeItFallsDue() {
        val chooser = chooser(singles + group)
        chooser.showSingles(4)
        assertEquals(SlideMode.SINGLE, chooser.next(context(), null)!!.mode)
    }

    @Test fun aCollageWithNothingUsableLeavesASingleAndStaysDue() {
        val chooser = chooser(singles + group)
        chooser.showSingles(5)
        val slide = chooser.next(context(usable = false), null)!!
        assertEquals(SlideMode.SINGLE, slide.mode)
        assertTrue("it is tried again on the next slide", chooser.cadence.due(5))
    }

    @Test fun twoOppositeOrientationPhotosMakeAPairAndLeaveTheQueue() {
        val queue = (0 until 6).map { FramePhoto("q$it", "u", (22_000L + it) * day) }
        val chooser = chooser(queue)
        val slide = chooser.next(context(photos = queue, collages = false, pairs = true, size = { portrait }), null)!!
        assertEquals(SlideMode.PAIR, slide.mode)
        assertEquals(listOf("q0", "q1"), slide.photos.map { it.id })
        assertEquals(listOf("q2", "q3", "q4", "q5"), chooser.playlist.drop(chooser.index).map { it.id })
    }

    @Test fun matchingOrientationStaysSingle() {
        val queue = (0 until 6).map { FramePhoto("q$it", "u", (22_000L + it) * day) }
        val slide = chooser(queue).next(context(photos = queue, collages = false, pairs = true, size = { landscape }), null)!!
        assertEquals(SlideMode.SINGLE, slide.mode)
    }

    @Test fun thePreviousSlidesPhotosAreNotRepeatedInAPair() {
        val queue = (0 until 6).map { FramePhoto("q$it", "u", (22_000L + it) * day) }
        val last = FrameSlide(listOf(queue[0]))
        val slide = chooser(queue).next(context(photos = queue, collages = false, pairs = true, size = { portrait }), last)!!
        assertEquals(listOf("q1", "q2"), slide.photos.map { it.id })
    }

    @Test fun theCollageDateIsChosenBeforeTheCollageFallsDue() {
        // The collage's photos are not in the queue, so they must be named for download in advance.
        val chooser = chooser(singles)
        chooser.showSingles(4)
        val plan = chooser.preloadPlan(context(photos = singles + group, cached = emptySet()), depth = 3)
        assertEquals("the whole candidate pool is queued for download", CollageSelection.LOOKAHEAD, plan.size)
        assertTrue(plan.take(plan.count { it.id.startsWith("d") }).all { it.id.startsWith("d") } && plan.any { it.id.startsWith("d") })
        assertTrue(chooser.collagePlan.isNotEmpty())
    }

    @Test fun planningFarFromACollageLooksOnlyAtTheQueue() {
        val chooser = chooser(singles)
        chooser.showSingles(1)
        val plan = chooser.preloadPlan(context(cached = emptySet()), depth = 3)
        assertEquals(listOf("s0", "s1", "s2"), plan.map { it.id })
        assertTrue(chooser.collagePlan.isEmpty())
    }

    @Test fun anAlbumChangeForgetsTheChosenDate() {
        val chooser = chooser(singles)
        chooser.showSingles(4)
        chooser.preloadPlan(context(cached = emptySet()), depth = 3)
        chooser.resetForAlbum()
        assertTrue(chooser.collagePlan.isEmpty())
        assertEquals(0, chooser.cadence.singles)
    }

    @Test fun claimRecordsPlaysAndKeepsThosePhotosOutOfAnyCollageThisCycle() {
        val chooser = chooser(singles + group)
        val history = HashMap<String, PlayRecord>()
        chooser.claim(listOf("d0", "d1"), history, 1_000L)
        assertEquals(PlayRecord(1_000L, 1), history["d0"])
        chooser.showSingles(5)
        val slide = chooser.next(context(), null)!!
        assertEquals(SlideMode.COLLAGE, slide.mode)
        assertTrue("a photo already shown this cycle is not shown again", slide.photos.none { it.id == "d0" || it.id == "d1" })
    }

    @Test fun aNewCycleMakesClaimedPhotosEligibleAgain() {
        val chooser = chooser(singles + group)
        chooser.claim(group.map { it.id }, HashMap(), 1L)
        chooser.load(singles + group, emptySet())
        chooser.showSingles(5)
        assertTrue(chooser.next(context(), null)!!.photos.all { it.id.startsWith("d") })
    }

    @Test fun aCollageNeverTakesWhatTheCycleThinnedOut() {
        val chooser = SlideChooser(Random(1)).apply { load(singles, singles.map { it.id }.toSet(), group.map { it.id }.toSet()) }
        chooser.showSingles(5)
        val slide = chooser.next(context(), null)!!
        assertTrue(slide.photos.none { it.id.startsWith("d") })
        assertEquals("the only day with enough photos was thinned out, so no collage could be made", SlideMode.SINGLE, slide.mode)
        assertEquals(1, chooser.collageSkips)
    }

    @Test fun aSkippedCollageIsRecordedWithWhatEachThemeHad() {
        val chooser = chooser(singles + group)
        val seen = ArrayList<Triple<String, String, Map<String, Any?>>>()
        chooser.log = { cat, type, fields -> seen += Triple(cat, type, fields) }
        chooser.showSingles(5)
        chooser.next(context(usable = false), null)
        val skipped = seen.single { it.first == "collage" && it.second == "skipped" }.third
        val tried = skipped["tried"] as List<*>
        assertTrue("every theme tried is listed", tried.isNotEmpty())
        tried.forEach { t -> t as Map<*, *>; assertEquals("nothing was usable", 0, t["fitted"]); assertEquals(0, t["usable"]) }
    }

    @Test fun aCollageWithNothingUsableIsCountedAsSkipped() {
        val chooser = chooser(singles + group)
        chooser.showSingles(5)
        chooser.next(context(usable = false), null)
        assertEquals(1, chooser.collageSkips)
        assertEquals(0, chooser.collagesChosen)
    }

    @Test fun theReportCountsShownSkippedAndFallbackCollages() {
        val chooser = chooser(singles + group)
        assertEquals("0 shown, 0 skipped for want of eligible ready photos, 0 from the other source", chooser.collageReport())
        chooser.showSingles(5)
        chooser.next(context(usable = false), null)
        chooser.next(context(), null)
        assertEquals("1 shown, 1 skipped for want of eligible ready photos, 0 from the other source", chooser.collageReport())
    }

    @Test fun aPreviewLeavesTheQueueTheCadenceAndTheCountersAlone() {
        val chooser = chooser(singles + group)
        chooser.showSingles(3)
        val before = chooser.playlist
        val preview = chooser.previewCollage(context(), 3)
        assertEquals(3, preview.photos.size)
        assertTrue(preview.photos.all { it.id.startsWith("d") })
        assertEquals(before, chooser.playlist)
        assertEquals(0, chooser.index)
        assertEquals(3, chooser.cadence.singles)
        assertEquals(0, chooser.collagesChosen)
        assertEquals(0, chooser.collageSkips)
        assertTrue(preview.notes.single().contains("pool=6 cached=6 fitted=3"))
    }

    @Test fun aPreviewFollowsTheSameEligibilityAsPlayback() {
        val chooser = chooser(singles + group)
        chooser.claim(listOf("d0", "d1", "d2", "d3"), HashMap(), 1L)
        val preview = chooser.previewCollage(context(), 2)
        assertEquals(setOf("d4", "d5"), preview.photos.map { it.id }.toSet())
    }

    @Test fun aPreviewWithNothingReadyReportsWhatItFound() {
        val preview = chooser(singles + group).previewCollage(context(cached = emptySet(), usable = false), 2)
        assertTrue(preview.photos.isEmpty())
        assertEquals(null, preview.themeId)
        assertEquals("one theme was on, so one note", 1, preview.notes.size)
        val both = chooser(singles + group).previewCollage(context(cached = emptySet(), usable = false, themes = setOf("day", "outing")), 2)
        assertEquals("both themes were tried", 2, both.notes.size)
    }

    @Test fun thePoolToDownloadForAPreviewIsAtMostSixPhotosFromTheChosenDate() {
        val pool = chooser(singles + group).previewPool(context(cached = emptySet()), 2)
        assertEquals(6, pool.size)
        assertTrue(pool.all { it.id.startsWith("d") })
    }

    @Test fun aNewPresentationIsAClassInTheList() {
        val fixed = object : Presentation {
            override val mode = SlideMode.PAIR
            override fun due(ctx: SlideContext, cadence: CollageCadence) = true
            override fun propose(ctx: SlideContext, queue: SlideQueue, avoid: Set<String>, last: FrameSlide?) = queue.upcoming.takeLast(2)
        }
        val chooser = SlideChooser(Random(1), listOf(fixed)).apply { load(singles, singles.map { it.id }.toSet()) }
        val slide = chooser.next(context(photos = singles, collages = false, pairs = true), null)!!
        assertEquals(SlideMode.PAIR, slide.mode)
        assertEquals(listOf("s18", "s19"), slide.photos.map { it.id })
        assertTrue("what it took leaves the queue", chooser.playlist.none { it.id == "s19" })
    }

    @Test fun aPresentationThatCannotMakeASlideLeavesItToTheNextOne() {
        val never = object : Presentation {
            override val mode = SlideMode.PAIR
            override fun due(ctx: SlideContext, cadence: CollageCadence) = true
            override fun propose(ctx: SlideContext, queue: SlideQueue, avoid: Set<String>, last: FrameSlide?): List<FramePhoto>? = null
        }
        val chooser = SlideChooser(Random(1), listOf(never)).apply { load(singles, singles.map { it.id }.toSet()) }
        assertEquals("s0", chooser.next(context(photos = singles, collages = false), null)!!.photos.single().id)
    }

    @Test fun aSingleKeepsItsPhotoInTheCycleAsPlayed() {
        val chooser = chooser(singles)
        chooser.next(context(photos = singles, collages = false), null)
        assertEquals(1, chooser.index)
        assertEquals(singles.size, chooser.playlist.size)
    }

    private fun SlideContext.withSharp(sharp: (FramePhoto) -> Boolean) =
        SlideContext(photos, cachedIds, isCached, size, usableForCollage, hashes, width, height, collages, collageEvery, themes, pairs, seen, sharp)

    @Test fun aSoftPhotoAtTheHeadIsPassedOverNotShown() {
        val chooser = chooser(singles)
        val slide = chooser.next(context(photos = singles, collages = false).withSharp { it.id != "s0" && it.id != "s1" }, null)!!
        assertEquals("s2", slide.photos.single().id)
        assertEquals(3, chooser.index)
    }

    @Test fun aSoftPhotoIsNeverPartOfAPair() {
        val queue = (0 until 6).map { FramePhoto("q$it", "u", (22_000L + it) * day) }
        val chooser = chooser(queue)
        val slide = chooser.next(context(photos = queue, collages = false, pairs = true, size = { portrait }).withSharp { it.id != "q1" }, null)!!
        assertEquals(SlideMode.PAIR, slide.mode)
        assertEquals(listOf("q0", "q2"), slide.photos.map { it.id })
    }

    @Test fun aQueueOfOnlySoftPhotosGivesNoSlideInsteadOfAShowingOne() {
        assertEquals(null, chooser(singles).next(context(photos = singles, collages = false).withSharp { false }, null))
    }

    @Test fun softPhotosAreNotClaimedSoTheyAreNotCountedAsShown() {
        val chooser = chooser(singles)
        val history = HashMap<String, PlayRecord>()
        val slide = chooser.next(context(photos = singles, collages = false).withSharp { it.id != "s0" }, null)!!
        chooser.claim(slide.photos.map { it.id }, history, 1L)
        assertTrue("s0" !in history)
    }

    // ---- Show Pair on a portrait frame: a landscape photo never goes up alone ----

    private fun sized(id: String, w: Int, h: Int) = FramePhoto(id, "u", 20_000L * day, width = w, height = h)
    private fun land(id: String) = sized(id, 1200, 800)
    private fun port(id: String) = sized(id, 800, 1200)

    /** A 1080 by 1920 portrait frame with pairs on and every photo downloaded, sizes from the album. */
    private fun portraitFrame(photos: List<FramePhoto>, cached: Set<String> = photos.map { it.id }.toSet()) =
        SlideContext(photos, cached, { it.id in cached }, { null }, { true }, emptyMap(), 1080, 1920, false, 5, setOf("day"), true)

    @Test fun aLandscapePhotoWithoutAPartnerWaitsInsteadOfGoingUpAlone() {
        val playlist = listOf(land("L1"), port("P1"), port("P2"), port("P3"))
        val chooser = chooser(playlist)
        val slide = chooser.next(portraitFrame(playlist), null)!!
        assertEquals(SlideMode.SINGLE, slide.mode)
        assertEquals("the portrait photo is shown and the landscape one is sent back", "P1", slide.photos.single().id)
        assertTrue("L1 is still in the cycle, later", chooser.playlist.drop(chooser.index).any { it.id == "L1" })
    }

    @Test fun twoLandscapePhotosPairEvenWhenThePartnerIsFarAhead() {
        val playlist = listOf(land("L1")) + (1..20).map { port("P$it") } + listOf(land("L2"))
        val slide = chooser(playlist).next(portraitFrame(playlist), null)!!
        assertEquals(SlideMode.PAIR, slide.mode)
        assertEquals(listOf("L1", "L2"), slide.photos.map { it.id })
    }

    @Test fun thePartnerIsDownloadedAheadOfTime() {
        val playlist = listOf(land("L1")) + (1..20).map { port("P$it") } + listOf(land("L2"))
        val plan = chooser(playlist).preloadPlan(portraitFrame(playlist, cached = emptySet()), 4).map { it.id }
        assertTrue("L1 first, and L2 although it is 21 places away: $plan", plan.first() == "L1" && "L2" in plan)
    }

    @Test fun aPhotoWithNoPartnerAnywhereIsLeftOutAfterAFewWaitsAndNeverShownAlone() {
        val playlist = listOf(land("L1")) + (1..30).map { port("P$it") }
        val chooser = chooser(playlist)
        val ctx = portraitFrame(playlist)
        val shown = (1..30).map { chooser.next(ctx, null)!!.photos.single().id }
        assertTrue("L1 never went up", "L1" !in shown)
    }

    @Test fun whenBarsAreNotAllowedAndNothingElseIsLeftTheFrameKeepsItsPicture() {
        val playlist = listOf(land("L1"))
        assertEquals("nothing is shown that would leave unused space", null, chooser(playlist).next(portraitFrame(playlist), null))
    }

    @Test fun withFillOffTheLastPhotoIsShownWholeRatherThanLeavingTheFrameWithNothing() {
        val playlist = listOf(land("L1"))
        val ctx = SlideContext(playlist, setOf("L1"), { true }, { null }, { true }, emptyMap(), 1080, 1920, false, 5, setOf("day"), true, fill = false)
        assertEquals("L1", chooser(playlist).next(ctx, null)!!.photos.single().id)
    }

    @Test fun withPairsOffALandscapePhotoIsAnOrdinarySingle() {
        val playlist = listOf(land("L1"), port("P1"))
        val ctx = SlideContext(playlist, playlist.map { it.id }.toSet(), { true }, { null }, { true }, emptyMap(), 1080, 1920, false, 5, setOf("day"), false)
        assertEquals("L1", chooser(playlist).next(ctx, null)!!.photos.single().id)
    }

    @Test fun aPhotoThatMatchesTheFrameIsNeverHeldBack() {
        val playlist = listOf(port("P1"), land("L1"))
        assertEquals("P1", chooser(playlist).next(portraitFrame(playlist), null)!!.photos.single().id)
    }

    @Test fun aSquarePhotoDoesNotFillAPortraitFrameSoItIsPairedToo() {
        val sq = { id: String -> sized(id, 1000, 1000) }
        val playlist = listOf(sq("Q1")) + (1..5).map { port("P$it") } + listOf(sq("Q2"))
        val slide = chooser(playlist).next(portraitFrame(playlist), null)!!
        assertEquals(SlideMode.PAIR, slide.mode)
        assertEquals(listOf("Q1", "Q2"), slide.photos.map { it.id })
    }

    @Test fun aPortraitPhotoThatFillsTheFrameIsShownAloneEvenIfItIsNotTheFramesExactShape() {
        val playlist = listOf(sized("T1", 1500, 2000), port("P1"))   // 3:4 loses a quarter filling a 9:16 frame, the most allowed
        assertEquals("T1", chooser(playlist).next(portraitFrame(playlist), null)!!.photos.single().id)
    }

    @Test fun aLandscapeAndASquareCanPairWhenTheyFitTogether() {
        val playlist = listOf(land("L1"), sized("Q1", 1000, 1000)) + (1..4).map { port("P$it") }
        val slide = chooser(playlist).next(portraitFrame(playlist), null)!!
        assertEquals(SlideMode.PAIR, slide.mode)
    }
}
