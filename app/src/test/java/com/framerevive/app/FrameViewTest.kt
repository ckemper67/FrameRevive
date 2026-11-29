package com.framerevive.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the page's own wording functions (FrameWeb.viewScript) under Node.js, with the state the frame sends, and checks the text they produce.
 * They are skipped, not failed, on a machine without Node.js: set NODE to its path if it is not in a usual place.
 */
class FrameViewTest {
    private val node: String? = listOfNotNull(System.getenv("NODE"), "/opt/homebrew/bin/node", "/usr/local/bin/node", "/usr/bin/node").firstOrNull { File(it).canExecute() }

    private fun view(state: FrameApi.Snapshot, expression: String): String {
        assumeTrue("Node.js is not installed", node != null)
        val dir = kotlin.io.path.createTempDirectory("frameview").toFile()
        try {
            val script = File(dir, "view.js").apply { writeText(FrameWeb.viewScript) }
            val json = File(dir, "state.json").apply { writeText(FrameApi.stateJson(state)) }
            val program = "const fs=require('fs');const v=new Function(fs.readFileSync(process.argv[1],'utf8')+';return {esc,formatTime,formatShort,formatDay,returnInterval,favoriteSummaryText,favoriteLogText,captionText,healthView,albumLineHtml,playbackHtml};')();" +
                "const s=JSON.parse(fs.readFileSync(process.argv[2],'utf8'));process.stdout.write(String(eval(process.argv[3])));"
            val process = ProcessBuilder(node, "-e", program, script.path, json.path, expression).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            assertEquals("node: $out", 0, process.waitFor())
            return out
        } finally { dir.deleteRecursively() }
    }
    private val base = StateFixture.sample()
    private fun withNow(f: (FrameApi.Now) -> FrameApi.Now) = base.copy(now = f(base.now))
    private fun withFavorites(f: (FrameApi.Favorites) -> FrameApi.Favorites) = base.copy(favorites = f(base.favorites))

    @Test fun theCaptionNamesACollageOrPairAndMarksAStarredPhoto() {
        assertEquals("Now showing: March 4, 2021", view(base, "v.captionText(s)"))
        assertEquals("Now showing: Collage, March 4, 2021 \u2605", view(withNow { it.copy(collage = true, starred = true) }, "v.captionText(s)"))
        assertEquals("Now showing: Pair, March 4, 2021", view(withNow { it.copy(pair = true) }, "v.captionText(s)"))
        assertEquals("Now showing: Collage", view(withNow { it.copy(collage = true, caption = "") }, "v.captionText(s)"))
        assertEquals("nothing is on screen yet", "", view(withNow { it.copy(caption = "") }, "v.captionText(s)"))
    }

    @Test fun ownerTextInTheAlbumTitleCannotBecomeMarkup() {
        val html = view(StateFixture.sample(title = "<img src=x onerror=alert(1)> & \"co\""), "v.albumLineHtml(s)")
        assertFalse(html, html.contains("<img")); assertTrue(html, html.contains("&lt;img src=x onerror=alert(1)&gt; &amp; &quot;co&quot;"))
        assertTrue(html.contains("3204 photos \u00b7 2 waiting \u00b7 refreshed not yet"))
    }

    @Test fun thePictureControlsAreOneRowLikeAMediaPlayerAndFollowThePausedAndFavoriteState() {
        val html = view(base, "v.playbackHtml(s)")
        val order = listOf("value=\"previous\"", "value=\"pause\"", "value=\"next\"", "value=\"favorite\"").map { html.indexOf(it) }
        assertTrue(order.all { it >= 0 }); assertEquals(order.sorted(), order)
        assertEquals("one form holds the row", 1, Regex("<form").findAll(html).count())
        assertTrue(html.contains("Playback: <strong>Playing</strong>")); assertTrue(html.contains("aria-label=\"Favorite this photo\""))
        val paused = view(withNow { it.copy(playbackPaused = true, slideFavorite = true, photoLoading = true) }, "v.playbackHtml(s)")
        assertTrue(paused.contains("value=\"resume\"")); assertFalse(paused.contains("value=\"pause\""))
        assertTrue(paused.contains("aria-label=\"Remove from favorites\"")); assertTrue(paused.contains("&#9733;")); assertTrue(paused.contains("Unfavorite"))
        assertTrue(paused.contains("Paused</strong> \u00b7 Loading photo"))
    }

    @Test fun theFavoritesSentencesSayWhatTheyUsedToSay() {
        assertEquals("No favorites yet. Star a photo from the frame's controls or the button below.", view(base, "v.favoriteSummaryText(s)"))
        val some = withFavorites { it.copy(count = 12, fromGoogle = 3, percent = 10, perDay = 2.4, returnDays = 5.0) }
        assertEquals("12 favorites (3 from Google). About 2 a day; each one comes back about every 5 days.", view(some, "v.favoriteSummaryText(s)"))
        assertEquals("1 favorite. About 1 a day; each one comes back about every day.", view(withFavorites { it.copy(count = 1, percent = 10, perDay = 0.4, returnDays = 1.0) }, "v.favoriteSummaryText(s)"))
        assertEquals("12 favorites. Favorites are not shown more often.", view(withFavorites { it.copy(count = 12, percent = 0) }, "v.favoriteSummaryText(s)"))
        listOf(1.4 to "about every day", 3.0 to "about every 3 days", 20.0 to "about every 3 weeks", 90.0 to "about every 3 months").forEach { (days, text) -> assertEquals(text, view(base, "v.returnInterval($days)")) }
    }

    @Test fun theFavoritesLogSaysWhatWasShownAndSince() {
        assertEquals("No favorite has been shown since counting began.", view(base, "v.favoriteLogText(s)"))
        val log = withFavorites { it.copy(shownToday = 3, shownLast7 = 11, shownTotal = 40, countingSinceEpochDay = 20_784L, distinctShown = 9) }
        assertEquals("Favorites shown: 3 today, 11 in the last 7 days, 40 since " + view(log, "v.formatDay(s.favorites.countingSinceEpochDay)") + " (9 different ones).", view(log, "v.favoriteLogText(s)"))
        assertTrue(view(log, "v.formatDay(20784)").contains("2026"))
    }

    @Test fun theHealthLineSendsYouToTheTabsThatExist() {
        fun health(f: (FrameApi.Health) -> FrameApi.Health = { it }, album: FrameApi.Album = base.album) = view(base.copy(health = f(base.health), album = album), "JSON.stringify(v.healthView(s))")
        assertTrue(health().contains("\"tone\":\"healthy\"")); assertTrue(health().contains("Working normally")); assertFalse(health().contains("text-link"))
        val setup = health({ it.copy(needsSetup = true) })
        assertTrue(setup.contains("No album connected")); assertTrue(setup.contains("href='#albums'")); assertTrue(setup.contains("\"tone\":\"attention\""))
        val broken = health(album = base.album.copy(lastSyncError = "boom"))
        assertTrue(broken.contains("Connection needs attention")); assertTrue(broken.contains("href='#advanced'")); assertFalse(broken.contains("#setup") || broken.contains("#debug"))
        assertTrue(health({ it.copy(syncing = true) }).contains("Refreshing your album"))
    }

    @Test fun anUnrecordedTimeSaysNotYetAndARecordedOneIsShownInTheFramesZone() {
        assertEquals("Not yet", view(base, "v.formatTime(null,s.zoneId)"))
        val noon = view(base, "v.formatTime(Date.UTC(2026,0,15,20,0,0),'America/Los_Angeles')")
        assertTrue(noon, noon.contains("12:00:00")); assertTrue(noon, noon.contains("2026"))
    }

    @Test fun theWholePageScriptIsValidJavaScript() {
        assumeTrue("Node.js is not installed", node != null)
        val html = FrameWeb.render(FrameWeb.State(emptyMap(), emptySet()), FrameApi.stateJson(base))
        val scripts = Regex("<script>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html).map { it.groupValues[1] }.toList()
        assertTrue("the page has its script", scripts.isNotEmpty())
        val dir = kotlin.io.path.createTempDirectory("framescript").toFile()
        try {
            scripts.forEachIndexed { i, text ->
                val file = File(dir, "script$i.js").apply { writeText(text) }
                val process = ProcessBuilder(node, "--check", file.path).redirectErrorStream(true).start()
                val out = process.inputStream.bufferedReader().readText()
                assertEquals("script $i: $out", 0, process.waitFor())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun theAlbumLineShowsWhenTheFrameLastCheckedAndWhenItLastReadTheAlbum() {
        val read = 1_795_960_800_000L
        val now = base.copy(timeMs = read + 3_600_000, album = base.album.copy(lastCountCheck = read + 1_800_000, lastSuccessfulSync = read))
        val line = view(now, "v.albumLineHtml(s)")
        assertTrue(line, Regex("waiting \u00b7 checked .* \u00b7 refreshed ").containsMatchIn(line))
        assertEquals("same day: the time only", view(now, "new Intl.DateTimeFormat(undefined,{timeStyle:'short',timeZone:s.zoneId}).format(new Date(s.album.lastSuccessfulSync))"),
            view(now, "v.formatShort(s.album.lastSuccessfulSync,s.zoneId,s.timeMs)"))
        val older = view(now, "v.formatShort(s.timeMs-3*86400000,s.zoneId,s.timeMs)")
        assertTrue("another day: the date as well ($older)", older.contains("2026"))
        assertFalse("no check yet means no checked part", view(base, "v.albumLineHtml(s)").contains("checked"))
    }
}
