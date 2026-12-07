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
            val program = "const fs=require('fs');const v=new Function(fs.readFileSync(process.argv[1],'utf8')+';return {retryDelay,staleBuild,sectionOf,sectionFieldNames,autosaveBody,typedDirty,requestsFor,esc,formatTime,formatShort,formatDay,sourceText,albumsHtml,weightStops,weightIndex,weightLabel,MAX_ALBUMS,legacyNoticeHtml,connectionHtml,gestureHtml,powerHtml,updateHtml,offsetText,frameClockHtml,themeLabel,preloadView,favoriteAlbumSummaryText,favoriteAlbumStatusText,returnInterval,favoriteSummaryText,favoriteLogText,captionText,healthView,albumLineHtml,playbackHtml};')();" +
                "const s=JSON.parse(fs.readFileSync(process.argv[2],'utf8'));process.stdout.write(String(eval(process.argv[3])));"
            val process = ProcessBuilder(node, "-e", program, script.path, json.path, expression).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            assertEquals("node: $out", 0, process.waitFor())
            return out
        } finally { dir.deleteRecursively() }
    }
    private val BS_MID = "\u00b7"; private val BS_EMD = "\u2014"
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

    private fun summaryFor(count: Int, percent: Int, slots: Double): String {
        val (perDay, returnDays) = FrameApi.favoritePace(count, percent, slots)
        return view(withFavorites { it.copy(count = count, percent = percent, perDay = perDay, returnDays = returnDays) }, "v.favoriteSummaryText(s)").substringAfter("favorites. ").substringAfter("favorite. ")
    }

    @Test fun theSummaryIsInPlainWordsForTheOldCases() {
        assertEquals("About 12 a day; each one comes back about every 8 days.", summaryFor(100, 5, 240.0))
        assertEquals("About 12 a day; each one comes back about every 4 weeks.", summaryFor(300, 5, 240.0))
        assertEquals("About 24 a day; each one comes back about every 2 days.", summaryFor(50, 10, 240.0))
        assertEquals("a short list is shown once a day at most", "About 5 a day; each one comes back about every day.", summaryFor(5, 10, 240.0))
        assertEquals("Favorites are not shown more often.", summaryFor(100, 0, 240.0))
        assertNull(FrameApi.favoritePace(0, 10, 240.0).first); assertNull(FrameApi.favoritePace(5, 10, 0.0).first)
    }

    @Test fun theFavoritesLogSaysWhatWasShownAndSince() {
        assertEquals("No favorite has been shown since counting began.", view(base, "v.favoriteLogText(s)"))
        val log = withFavorites { it.copy(shownToday = 3, shownLast7 = 11, shownTotal = 40, countingSinceEpochDay = 20_784L, distinctShown = 9) }
        assertEquals("Favorites shown: 3 today, 11 in the last 7 days, 40 since " + view(log, "v.formatDay(s.favorites.countingSinceEpochDay)") + " (9 different ones).", view(log, "v.favoriteLogText(s)"))
        assertTrue(view(log, "v.formatDay(20784)").contains("2026"))
    }

    @Test fun theHealthLineSendsYouToTheTabsThatExist() {
        fun health(f: (FrameApi.Health) -> FrameApi.Health = { it }, album: FrameApi.Album = base.album) = view(base.copy(health = f(base.health), album = album), "JSON.stringify(v.healthView(s))")
        assertTrue(health().contains("\"tone\":\"healthy\"")); assertTrue(health().contains("Working normally")); assertFalse(health().contains("text-link")); assertTrue("a healthy frame shows no notice", health().contains("\"show\":false"))
        val setup = health({ it.copy(needsSetup = true) })
        assertTrue(setup.contains("No album connected")); assertTrue(setup.contains("href='#albums'")); assertTrue(setup.contains("\"tone\":\"attention\"")); assertTrue(setup.contains("\"show\":true"))
        val broken = health(album = base.album.copy(lastSyncError = "boom"))
        assertTrue(broken.contains("Connection needs attention")); assertTrue("the notice carries the error", broken.contains("boom")); assertTrue(broken.contains("\"show\":true")); assertTrue(broken.contains("href='#advanced'")); assertFalse(broken.contains("#setup") || broken.contains("#debug"))
        assertTrue(health({ it.copy(syncing = true) }).contains("Refreshing your album")); assertTrue(health({ it.copy(syncing = true) }).contains("\"show\":false"))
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

    @Test fun theLineAboutTheAlbumNamesEveryAlbumAndCountsThePool() {
        val rows = listOf(FrameApi.AlbumRow("legacy", "Family", 15_500, 15_389, 1L, 1.0), FrameApi.AlbumRow("k3a9xz", "Trip <b>", 43, 18, 1L, 1.0))
        val line = view(base.copy(albums = rows, album = base.album.copy(title = "Family", photoCount = 15_407)), "v.albumLineHtml(s)")
        assertTrue(line, line.contains("Family + Trip &lt;b&gt;") && line.contains("15407 photos"))
        assertFalse("a title is text, never markup", line.contains("<b>"))
        assertTrue("with no list the first album's title still shows", view(base.copy(albums = emptyList()), "v.albumLineHtml(s)").contains(base.album.title.take(5)))
    }

    private fun rows(vararg weights: Double) = weights.mapIndexed { i, w ->
        FrameApi.AlbumRow(if (i == 0) "legacy" else "k3a9x$i", if (i == 0) "Family" else "Trip \"$i\"", if (i == 0) 15_500 else 43, if (i == 0) 15_389 else 39, 1_700_000_000_000L, w) }

    @Test fun theWeightIsChosenOnSlidersStopsWithPlainWords() {
        assertEquals("[0.5,1,1.5,2,3,4,6,8,10]", view(base, "JSON.stringify(v.weightStops)"))
        assertEquals("Normal", view(base, "v.weightLabel(1)")); assertEquals("Half as often", view(base, "v.weightLabel(0.5)"))
        assertEquals("8 times as often", view(base, "v.weightLabel(8)")); assertEquals("7 times as often", view(base, "v.weightLabel(7)"))
        assertEquals("a saved weight between stops sits at the nearest stop", "5", view(base, "String(v.weightIndex(4.5))"))
        assertEquals("below the first stop is the first", "0", view(base, "String(v.weightIndex(0.1))"))
        assertEquals("5", view(base, "String(v.MAX_ALBUMS)"))
    }

    @Test fun theAlbumListIsOneLinePerAlbumWithASliderAndARemoveThatAsksFirst() {
        val html = view(base.copy(albums = rows(1.0, 4.5), album = base.album.copy(photoCount = 15_428)), "v.albumsHtml(s)")
        assertTrue(html, html.contains("Family") && html.contains("Trip &quot;1&quot;"))
        assertTrue("two albums are named as a set, with the pool", html.contains("ALBUMS") && html.contains("2 of 5") && html.contains("15428 photos in the mix"))
        assertTrue("an album that is partly copies says so", html.contains("39 in the mix"))
        assertEquals("a slider for each album", 2, Regex("type='range'").findAll(html).count())
        assertTrue("the weight 1 sits at its stop and says Normal", html.contains("value='1' data-weight-album=\"legacy\"") && html.contains("<output>Normal</output>"))
        assertTrue("a weight between stops sits at the nearest and says what it is", html.contains("value='5' data-weight-album=\"k3a9x1\"") && html.contains("<output>4.5 times as often</output>"))
        assertTrue(html, html.contains("aria-valuetext=\"Normal\"") && html.contains("aria-label=\"How often Family comes up\""))
        assertFalse("no number box and no Set button", html.contains("type='number'") || html.contains("value='albumWeight'"))
        assertEquals("one Remove for each album", 2, Regex("value='removeAlbum'").findAll(html).count())
        assertTrue(html, html.contains("name='albumId' value=\"k3a9x1\""))
        assertTrue("removing asks first, with the title escaped", html.contains("data-confirm=\"Remove Trip &quot;1&quot;?"))
        assertTrue("the order that decides duplicates is said", html.contains("checked in the order added"))
        assertFalse("the page does not show the pending count or the refresh time here", html.contains("waiting to display") || html.contains("Last refreshed"))
        assertFalse("the link of an album is never listed", html.contains("http"))
    }

    @Test fun oneAlbumHasNoSliderBecauseAWeightNeedsAnotherAlbum() {
        val html = view(base.copy(albums = rows(1.0)), "v.albumsHtml(s)")
        assertFalse(html, html.contains("type='range'")); assertFalse(html.contains("checked in the order added"))
        assertTrue(html, html.contains("ALBUM") && html.contains("1 of 5") && html.contains("Remove"))
    }

    @Test fun theFifthAlbumSaysThereIsNoRoomAndAnEmptyListSaysWhatToDo() {
        assertTrue(view(base.copy(albums = rows(1.0, 1.0, 1.0, 1.0, 1.0)), "v.albumsHtml(s)").contains("Remove one to add another"))
        assertFalse(view(base.copy(albums = rows(1.0, 1.0, 1.0, 1.0)), "v.albumsHtml(s)").contains("Remove one to add another"))
        assertTrue(view(base.copy(albums = emptyList()), "v.albumsHtml(s)").contains("No album is connected yet"))
    }

    /**
     * Moves the weight slider of the album "legacy" through [values] (slider positions, one change event each, without waiting between them) on the page's own
     * script, with [reply] as the frame's answer to the save and [next] as the state the page reads afterwards. Reports the saves sent, the message shown,
     * the slider's position afterwards and what the album list holds. [focused] puts the slider in the list as the element being used.
     */
    private fun runWeight(state: FrameApi.Snapshot, next: FrameApi.Snapshot, values: List<String>, reply: String, focused: Boolean = false): String {
        assumeTrue("Node.js is not installed", node != null)
        val html = FrameWeb.render(FrameWeb.State(emptyMap(), emptySet()), FrameApi.stateJson(state))
        val page = Regex("<script>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html).last().groupValues[1]
        val dir = kotlin.io.path.createTempDirectory("frameweight").toFile()
        try {
            val script = File(dir, "page.js").apply { writeText(page) }
            val json = File(dir, "state.json").apply { writeText(FrameApi.stateJson(state)) }
            val nextJson = File(dir, "next.json").apply { writeText(FrameApi.stateJson(next)) }
            val sections = File(dir, "sections.json").apply { writeText(FrameApi.sectionsJson()) }
            val program = """
                const fs=require('fs');const els={};const handlers={};const requests=[];const stateText=fs.readFileSync(process.argv[2],'utf8');const nextText=fs.readFileSync(process.argv[3],'utf8');
                function el(id){if(!els[id]){els[id]={id,dataset:{},style:{},className:'',_t:'',_h:'',hidden:false,elements:[],tabIndex:0,naturalWidth:0,src:'',
                  get textContent(){return this._t},set textContent(v){this._t=String(v)},get innerHTML(){return this._h},set innerHTML(v){this._h=String(v)},
                  setAttribute(){},getAttribute(){return null},addEventListener(){},focus(){},replaceWith(){},querySelectorAll(){return []},
                  querySelector(){return el(id+'>child')},getBoundingClientRect(){return {left:0,top:0,width:1,height:1}}};}return els[id];}
                const slider={tagName:'INPUT',type:'range',dataset:{weightAlbum:'legacy'},value:'1',nextElementSibling:{textContent:''},setAttribute(){}};
                const list=el('albumList');list.contains=x=>x===slider;
                const document={activeElement:process.argv[6]==='focused'?slider:null,
                  getElementById:id=>id==='frameState'?{textContent:stateText}:id==='frameSections'?{textContent:fs.readFileSync(process.argv[4],'utf8')}:el(id),
                  querySelector:q=>q.includes('option')?null:el('q:'+q),querySelectorAll:()=>[],addEventListener:(t,f)=>{(handlers[t]=handlers[t]||[]).push(f);},createElement:()=>el('created'),body:{appendChild(){}}};
                const window={getSelection:()=>null,open(){},addEventListener(){},isSecureContext:false};
                const reply=process.argv[5];
                const fetchStub=(u,o)=>{u=String(u);requests.push({url:u,body:o&&o.body||null});
                  const body=u.includes('/api/action/albumWeight')?JSON.parse(reply):u.includes('/api/state')?JSON.parse(nextText):{ok:true};return Promise.resolve({ok:true,json:async()=>body});};
                new Function('document','window','location','history','fetch','setTimeout','clearTimeout','navigator',fs.readFileSync(process.argv[1],'utf8'))(
                  document,window,{search:'?key=k',hash:'',href:'https://x/?key=k'},{replaceState(){}},fetchStub,()=>0,()=>{},{});
                const before=list.innerHTML;
                (async()=>{for(const v of JSON.parse(process.argv[7])){slider.value=v;for(const f of handlers.change||[])f({target:slider});}
                  for(let i=0;i<40;i++)await new Promise(r=>setImmediate(r));
                  process.stdout.write(JSON.stringify({saves:requests.filter(r=>r.url.includes('albumWeight')),message:el('actionResult')._t,value:slider.value,listChanged:list.innerHTML!==before,list:list.innerHTML}));})().catch(e=>{console.error(e&&e.stack||e);process.exit(2);});
            """.trimIndent()
            val values = values.joinToString(",", "[", "]") { "\"$it\"" }
            val process = ProcessBuilder(node, "-e", program, script.path, json.path, nextJson.path, sections.path, reply, if (focused) "focused" else "free", values).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            assertEquals("node: $out", 0, process.waitFor())
            return out
        } finally { dir.deleteRecursively() }
    }

    private val ok = """{"ok":true,"message":"Each photo ..."}"""

    @Test fun releasingTheSliderSavesTheStopsWeightAndThenShowsWhatTheFrameHolds() {
        val out = runWeight(base.copy(albums = rows(1.0, 1.0)), base.copy(albums = rows(4.0, 1.0)), listOf("5"), ok)
        assertTrue(out, out.contains("\"url\":\"/api/action/albumWeight?key=k\"") && out.contains("albumId=legacy&weight=4"))
        assertEquals("one save", 1, Regex("albumWeight\\?").findAll(out).count())
        assertTrue(out, out.contains("\"message\":\"Saved.\""))
        assertTrue("the list then shows the weight the frame holds", out.contains("value='5' data-weight-album=") && out.contains("4 times as often"))
    }

    @Test fun aRefusedSaveGivesTheReasonAndPutsTheSliderBack() {
        val out = runWeight(base.copy(albums = rows(1.0, 1.0)), base.copy(albums = rows(1.0, 1.0)), listOf("7"), """{"ok":false,"message":"That album is not connected."}""")
        assertTrue(out, out.contains("\"message\":\"That album is not connected.\"")); assertTrue("back at the stop of the saved weight", out.contains("\"value\":\"1\""))
    }

    @Test fun twoQuickMovesOfOneSliderSaveOnlyTheLastOne() {
        val out = runWeight(base.copy(albums = rows(1.0, 1.0)), base.copy(albums = rows(6.0, 1.0)), listOf("3", "6"), ok)
        assertEquals(out, 1, Regex("albumWeight\\?").findAll(out).count())
        assertTrue(out, out.contains("weight=6") && !out.contains("weight=3"))
    }

    @Test fun theRefreshDoesNotReplaceTheListWhileTheSliderIsInUse() {
        val used = runWeight(base.copy(albums = rows(1.0, 1.0)), base.copy(albums = rows(1.0, 1.0).map { it.copy(title = "Renamed") }), listOf("5"), ok, focused = true)
        assertTrue(used, used.contains("\"listChanged\":false") && !used.contains("Renamed"))
        val free = runWeight(base.copy(albums = rows(1.0, 1.0)), base.copy(albums = rows(1.0, 1.0).map { it.copy(title = "Renamed") }), listOf("5"), ok)
        assertTrue(free, free.contains("\"listChanged\":true") && free.contains("Renamed"))
    }

    private val payload = "<script>alert('private')</script>"
    private fun withHealth(f: (FrameApi.Health) -> FrameApi.Health) = base.copy(health = f(base.health))

    @Test fun ownerTextCannotBecomeMarkupInAnyLiveBlock() {
        val hostile = base.copy(
            album = base.album.copy(title = payload, sharedLink = payload, lastSyncError = payload, lastCountError = payload, lastPhotoError = payload, lastPhotoErrorAt = 1L),
            albums = listOf(FrameApi.AlbumRow("a1", payload, 3, 2, 1L, 1.0)),
            device = base.device.copy(lastGesture = payload, lastPowerEvent = payload), update = base.update.copy(status = payload, updateResult = payload))
        listOf("v.albumsHtml(s)", "v.albumLineHtml(s)", "v.connectionHtml(s)", "v.gestureHtml(s)", "v.healthView(s).html", "v.updateHtml(s)").forEach { call ->
            val html = view(hostile, call)
            assertFalse("$call: $html", html.contains("<script>")); assertTrue("$call: $html", html.contains("&lt;script&gt;"))
        }
    }

    @Test fun anAlbumNotConnectedAndASavedSessionAreToldApartAndOnlyTheSessionGetsTheNotice() {
        val none = withHealth { it.copy(needsSetup = true, shared = false) }
        assertEquals("Not connected", view(none, "v.sourceText(s)")); assertEquals("", view(none, "v.legacyNoticeHtml(s)"))
        val legacy = withHealth { it.copy(legacySession = true, shared = false) }
        assertEquals("Saved session (deprecated)", view(legacy, "v.sourceText(s)"))
        val notice = view(legacy, "v.legacyNoticeHtml(s)")
        assertTrue(notice.contains("<h2>Switch to a shared album link</h2>")); assertTrue(notice.contains("cannot be renewed here"))
        assertEquals("Shared album", view(base, "v.sourceText(s)")); assertEquals("", view(base, "v.legacyNoticeHtml(s)"))
    }

    @Test fun theConnectionBlockShowsTheEscapedAlbumLinkErrorsAndTimes() {
        val link = "https://photos.app.goo.gl/example?test=<unsafe>"
        val html = view(base.copy(album = base.album.copy(sharedLink = link, lastCountError = "boom", observedCount = 15500, lastCountCheck = 1_795_969_000_000L)), "v.connectionHtml(s)")
        assertTrue(html.contains("<dt>Album link</dt>")); assertTrue(html.contains("https://photos.app.goo.gl/example?test=&lt;unsafe&gt;")); assertFalse(html.contains(link))
        assertFalse("errors are in the notice, not here", html.contains("Needs attention") || html.contains("boom")); assertTrue(html.contains("<dd>15500</dd>")); assertTrue(html.contains("no account cookies"))
        val plain = view(base, "v.connectionHtml(s)")
        assertTrue(plain.contains("Not available")); assertFalse(plain.contains("past-error") || plain.contains("error-note"))
        assertTrue(view(withHealth { it.copy(shared = false, legacySession = true) }, "v.connectionHtml(s)").contains("Not used by this saved-session album"))
        assertTrue(view(withHealth { it.copy(syncing = true) }, "v.connectionHtml(s)").contains("In progress"))
    }

    @Test fun theUpdateGestureAndPowerLinesSayWhatTheyUsedTo() {
        val update = view(base, "v.updateHtml(s)")
        assertTrue(update.contains("Android install permission: not yet allowed. No APK staged.")); assertTrue(update.contains("Not device owner: Android asks on the frame before each installation."))
        assertTrue(update.contains("Last result: No silent update attempted yet."))
        val owner = view(base.copy(update = base.update.copy(installAllowed = true, staged = true), device = base.device.copy(deviceOwner = true)), "v.updateHtml(s)")
        assertTrue(owner.contains("allowed. A verified APK is staged.")); assertTrue(owner.contains("runs this frame as device owner"))
        assertTrue(view(base, "v.gestureHtml(s)").contains("Last hand gesture: <strong>None yet</strong><small>Not yet</small>"))
        assertEquals("Next wake: Schedule disabled", view(base, "v.powerHtml(s)"))
    }

    @Test fun theFrameClockShowsTheFramesTimeAndZoneWithItsOffset() {
        val html = view(base, "v.frameClockHtml(s)")
        assertTrue(html.contains("Time zone: America/Los_Angeles (-08:00)")); assertTrue(html.contains("Frame time: ")); assertTrue(html.contains("every 15 seconds"))
        assertEquals("Z", view(base, "v.offsetText(0)")); assertEquals("+05:30", view(base, "v.offsetText(19800)")); assertEquals("-08:00", view(base, "v.offsetText(-28800)"))
    }

    @Test fun thePreloadCollageAndPairLinesSayWhatTheyUsedTo() {
        assertEquals("Disabled", view(base.copy(preload = FrameApi.Preload("disabled", emptyList())), "v.preloadView(s).summary"))
        assertEquals("Waiting while frame is inactive", view(base.copy(preload = FrameApi.Preload("inactive", emptyList())), "v.preloadView(s).summary"))
        val busy = base.copy(preload = FrameApi.Preload("active", listOf(FrameApi.PreloadEntry(0L, "ready"), FrameApi.PreloadEntry(0L, "loading"), FrameApi.PreloadEntry(0L, "queued"), FrameApi.PreloadEntry(0L, "ready"))))
        assertEquals("Ready: 2 \u00b7 Loading: 1 \u00b7 Queued: 1 \u00b7 Failed: 0", view(busy, "v.preloadView(s).summary").replace(BS_MID, "\u00b7"))
        assertEquals("1. 1970-01-01 00:00:00.000 \u2014 Ready", view(busy, "v.preloadView(s).details").lines().first().replace(BS_EMD, "\u2014"))
        val onScreen = base.copy(collages = base.collages.copy(onScreen = 3, lastCollageTheme = "outing", dates = listOf("2021-03-04", "2021-03-05"), singles = 7, collagesChosen = 2, collageSkips = 1, themeFallbacks = 0))
        val line = view(onScreen, "v.preloadView(s).collages")
        assertTrue(line, line.startsWith("Collages: Every 20 individual photos")); assertTrue(line, line.contains("3-photo collage (one outing) on screen, dates 2021-03-04, 2021-03-05"))
        assertTrue(line, line.contains("Since start: 2 shown, 1 skipped for want of eligible ready photos, 0 from the other source"))
        assertEquals("Collages: Disabled", view(base.copy(settings = base.settings.copy(collages = false)), "v.preloadView(s).collages"))
        assertTrue(view(base, "v.preloadView(s).pairs").endsWith("up to 30% crop per photo")); assertEquals("Show pairs: Disabled", view(base.copy(settings = base.settings.copy(pairs = false)), "v.preloadView(s).pairs"))
        assertEquals("Last preview attempt: ", view(base, "v.preloadView(s).preview"))
    }

    @Test fun theFavoritesAlbumLinesSayWhatWasReadAndWhatIsHidden() {
        assertEquals("No favorites album connected.", view(withFavorites { it.copy(album = null) }, "v.favoriteAlbumSummaryText(s)"))
        assertEquals("Frame favorites: 12 photos, 10 shown as favorites, 1 un-starred here and hidden, 1 copies in the main album hidden so nothing shows twice.", view(base, "v.favoriteAlbumSummaryText(s)"))
        val plain = withFavorites { it.copy(album = it.album!!.copy(vetoedHere = 0, hidden = 0, favoriteAlbumNote = "Could not read.")) }
        assertEquals("Frame favorites: 12 photos, 10 shown as favorites. Could not read.", view(plain, "v.favoriteAlbumSummaryText(s)"))
        assertTrue(view(base, "v.favoriteAlbumStatusText(s)").startsWith("Last read: ")); assertTrue(view(base, "v.favoriteAlbumStatusText(s)").contains("every two minutes"))
        assertTrue(view(withFavorites { it.copy(album = null) }, "v.favoriteAlbumStatusText(s)").startsWith("Last read: Not yet."))
    }

    /** Runs the whole page script against a stand-in for the page's elements and reports which elements it wrote to and what it wrote. */
    private fun runPage(first: FrameApi.Snapshot, later: FrameApi.Snapshot): Map<String, String> {
        assumeTrue("Node.js is not installed", node != null)
        val html = FrameWeb.render(FrameWeb.State(emptyMap(), emptySet()), FrameApi.stateJson(first))
        val page = Regex("<script>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html).last().groupValues[1]
        val dir = kotlin.io.path.createTempDirectory("framepage").toFile()
        try {
            val script = File(dir, "page.js").apply { writeText(page) }
            val a = File(dir, "first.json").apply { writeText(FrameApi.stateJson(first)) }
            val b = File(dir, "later.json").apply { writeText(FrameApi.stateJson(later)) }
            val sections = File(dir, "sections.json").apply { writeText(FrameApi.sectionsJson()) }
            val program = """
                const fs=require('fs');const els={};let current=fs.readFileSync(process.argv[2],'utf8');
                function el(id){if(!els[id]){els[id]={id,dataset:{},style:{},className:'',_t:'',_h:'',hidden:false,elements:[],tabIndex:0,naturalWidth:0,src:'',
                  get textContent(){return this._t},set textContent(v){this._t=String(v);this.wrote=true},get innerHTML(){return this._h},set innerHTML(v){this._h=String(v);this.wrote=true},
                  setAttribute(){},getAttribute(){return null},addEventListener(){},focus(){},replaceWith(){},querySelectorAll(){return []},
                  querySelector(){return el(id+'>child')},getBoundingClientRect(){return {left:0,top:0,width:1,height:1}}};}return els[id];}
                const document={getElementById:id=>id==='frameState'?{textContent:fs.readFileSync(process.argv[2],'utf8')}:id==='frameSections'?{textContent:fs.readFileSync(process.argv[4],'utf8')}:el(id),
                  querySelector:q=>q.includes('option')?null:el('q:'+q),querySelectorAll:()=>[],addEventListener(){},createElement:()=>el('created'),body:{appendChild(){}}};
                const window={getSelection:()=>null,open(){},addEventListener(){},isSecureContext:false};
                const fetchStub=u=>Promise.resolve({ok:true,json:async()=>JSON.parse(String(u).includes('diagnostics')?'{"ok":true,"diagnostics":"report"}':fs.readFileSync(process.argv[3],'utf8'))});
                const api=new Function('document','window','location','history','fetch','setTimeout','clearTimeout','navigator',fs.readFileSync(process.argv[1],'utf8')+';return {updateStatus};')(
                  document,window,{search:'?key=k',hash:'',href:'https://x/?key=k'},{replaceState(){}},fetchStub,()=>0,()=>{},{});
                const out={};const snap=()=>{for(const id in els)if(els[id].wrote)out[id]=els[id]._h||els[id]._t;};snap();const before=Object.assign({},out);
                api.updateStatus().then(()=>{snap();process.stdout.write(JSON.stringify({before,after:out}));}).catch(e=>{console.error(e&&e.stack||e);process.exit(2);});
            """.trimIndent()
            val process = ProcessBuilder(node, "-e", program, script.path, a.path, b.path, sections.path).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            assertEquals("node: $out", 0, process.waitFor())
            return mapOf("json" to out)
        } finally { dir.deleteRecursively() }
    }

    @Test fun theWholePageScriptDrawsEveryLiveBlockFromTheEmbeddedStateAndRedrawsFromThePolledState() {
        val first = withHealth { it.copy(setupMessage = "Connected. Displaying Family.") }
        val result = runPage(first, first.copy(now = base.now.copy(playbackPaused = true), album = base.album.copy(title = "Polled title")))["json"].orEmpty()
        val before = result.substringAfter("\"before\":").substringBefore(",\"after\":")
        listOf("everydayStatus", "playbackState", "nowAlbum", "favoriteLog", "albumList", "setupStatus", "sourceNotice", "connectionStatus", "gestureStatus",
            "powerStatus", "updateStatus", "frameClock", "holidayStatus", "preloadSummary", "preloadDetails", "collageLine", "pairLine", "previewNote", "favoriteAlbumSummary",
            "favoriteAlbumStatus").forEach { id -> assertTrue("$id is drawn on load", before.contains("\"$id\":")) }
        assertTrue("the first draw shows the embedded state", before.contains("value=\\\"pause\\\"") && !before.contains("Polled title"))
        val after = result.substringAfter("\"after\":")
        assertTrue("a poll redraws from the new state", after.contains("value=\\\"resume\\\"") && after.contains("Polled title"))
    }

    private val sectionsLiteral get() = "JSON.parse('" + FrameApi.sectionsJson() + "')"

    @Test fun anAutoSaveSendsTheWholeSectionFromWhatIsSavedWithOnlyTheChangedControlOverlaid() {
        val saved = base.copy(settings = base.settings.copy(seconds = 30, crop = true, date = true))
        assertEquals("crop=on&seconds=30", view(saved, "v.autosaveBody($sectionsLiteral.playback, s.settings, 'date', false)"))
        assertEquals("crop=on&date=on&seconds=30", view(saved, "v.autosaveBody($sectionsLiteral.playback, s.settings, 'crop', true)"))
        assertEquals("a typed number the owner has not saved is never sent", "crop=on&date=on&seconds=30", view(saved, "v.autosaveBody($sectionsLiteral.playback, s.settings, 'crop', true)"))
        val mix = view(base, "v.autosaveBody($sectionsLiteral.mix, s.settings, 'recencyBias', 'newest')")
        listOf("recencyBias=newest", "recentPercent=50", "memoryDays=14", "skipBlurry=off", "favoriteShare=some", "collageEvery=20", "collages=on", "preload=on", "collageTheme_day=on", "collageTheme_anniversary=on")
            .forEach { assertTrue("$it in $mix", mix.split('&').contains(it)) }
        assertFalse("an off theme is left out", mix.contains("collageTheme_outing"))
        assertEquals("schedule=on&sleepEnd=07%3A00&sleepStart=22%3A00".split('&').sorted(), view(base.copy(settings = base.settings.copy(schedule = false)), "v.autosaveBody($sectionsLiteral.sleep, s.settings, 'schedule', true)").split('&').sorted())
        assertEquals("playback", view(base, "v.sectionOf($sectionsLiteral, 'date')")); assertEquals("mix", view(base, "v.sectionOf($sectionsLiteral, 'collageTheme_outing')"))
        assertEquals("null", view(base, "v.sectionOf($sectionsLiteral, 'nothing')"))
    }

    @Test fun onlyTypedFieldsThatDifferFromWhatIsSavedMakeTheSaveBarAppear() {
        assertEquals("false", view(base, "v.typedDirty(s.settings, {seconds:'30', brightness:'55', sleepStart:'22:00'})"))
        assertEquals("true", view(base, "v.typedDirty(s.settings, {seconds:'45'})"))
        assertEquals("false", view(base, "v.typedDirty(s.settings, {})"))
    }

    /** Fires a change on one control of the Display form and reports the requests made, the message shown, the control afterwards and the save bar. */
    private fun runChange(state: FrameApi.Snapshot, control: String, settingsReply: String): String {
        assumeTrue("Node.js is not installed", node != null)
        val html = FrameWeb.render(FrameWeb.State(emptyMap(), emptySet()), FrameApi.stateJson(state))
        val page = Regex("<script>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html).last().groupValues[1]
        val dir = kotlin.io.path.createTempDirectory("framechange").toFile()
        try {
            val script = File(dir, "page.js").apply { writeText(page) }
            val json = File(dir, "state.json").apply { writeText(FrameApi.stateJson(state)) }
            val sections = File(dir, "sections.json").apply { writeText(FrameApi.sectionsJson()) }
            val program = """
                const fs=require('fs');const els={};const handlers={};const requests=[];const stateText=fs.readFileSync(process.argv[2],'utf8');
                function el(id){if(!els[id]){els[id]={id,dataset:{},style:{},className:'',_t:'',_h:'',hidden:false,elements:[],tabIndex:0,naturalWidth:0,src:'',
                  get textContent(){return this._t},set textContent(v){this._t=String(v)},get innerHTML(){return this._h},set innerHTML(v){this._h=String(v)},
                  setAttribute(){},getAttribute(){return null},addEventListener(){},focus(){},replaceWith(){},querySelectorAll(){return []},
                  querySelector(){return el(id+'>child')},getBoundingClientRect(){return {left:0,top:0,width:1,height:1}}};}return els[id];}
                const control=JSON.parse(process.argv[4]);const bar=el('saveBar');bar.hidden=true;
                const form={id:'displaySettings',elements:[],querySelector:()=>bar};
                const target=Object.assign({tagName:'INPUT',form},control);form.elements=[target];
                const document={getElementById:id=>id==='frameState'?{textContent:stateText}:id==='frameSections'?{textContent:fs.readFileSync(process.argv[3],'utf8')}:id==='displaySettings'?form:id==='mixSettings'?null:el(id),
                  querySelector:q=>q.includes('option')?null:el('q:'+q),querySelectorAll:()=>[],addEventListener:(t,f)=>{(handlers[t]=handlers[t]||[]).push(f);},createElement:()=>el('created'),body:{appendChild(){}}};
                const window={getSelection:()=>null,open(){},addEventListener(){},isSecureContext:false};
                const reply=process.argv[5];
                const fetchStub=(u,o)=>{u=String(u);requests.push({url:u,body:o&&o.body||null});
                  const body=u.includes('/api/settings/')?JSON.parse(reply):u.includes('diagnostics')?{ok:true,diagnostics:'r'}:JSON.parse(stateText);return Promise.resolve({ok:true,json:async()=>body});};
                new Function('document','window','location','history','fetch','setTimeout','clearTimeout','navigator',fs.readFileSync(process.argv[1],'utf8'))(
                  document,window,{search:'?key=k',hash:'',href:'https://x/?key=k'},{replaceState(){}},fetchStub,()=>0,()=>{},{});
                (async()=>{const kind=control.fire||'change';for(const f of handlers[kind]||[])f({target});
                  for(let i=0;i<30;i++)await new Promise(r=>setImmediate(r));
                  process.stdout.write(JSON.stringify({requests:requests.filter(r=>r.url.includes('/api/settings/')),message:el('actionResult')._t,checked:target.checked,value:target.value,barHidden:bar.hidden}));})().catch(e=>{console.error(e&&e.stack||e);process.exit(2);});
            """.trimIndent()
            val process = ProcessBuilder(node, "-e", program, script.path, json.path, sections.path, control, settingsReply).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            assertEquals("node: $out", 0, process.waitFor())
            return out
        } finally { dir.deleteRecursively() }
    }

    @Test fun changingAToggleSavesItAtOnceFromWhatIsSavedAndSaysSo() {
        val out = runChange(base, """{"name":"date","type":"checkbox","checked":false}""", """{"ok":true,"message":"Saved."}""")
        assertTrue(out, out.contains("\"url\":\"/api/settings/playback?key=k\"")); assertTrue(out, out.contains("\"body\":\"crop=on&seconds=30\""))
        assertTrue(out, out.contains("\"message\":\"Saved.\"")); assertTrue("the toggle stays as chosen", out.contains("\"checked\":false"))
        assertEquals("one request, no full form post", 1, Regex("/api/settings/").findAll(out).count())
    }

    @Test fun aRefusedAutoSaveGivesTheReasonAndPutsTheControlBack() {
        val out = runChange(base, """{"name":"ambient","type":"checkbox","checked":false}""", """{"ok":false,"message":"Choose 5 to 100 percent brightness."}""")
        assertTrue(out, out.contains("\"message\":\"Choose 5 to 100 percent brightness.\"")); assertTrue("the toggle goes back to what is saved", out.contains("\"checked\":true"))
    }

    @Test fun aSelectSavesAtOnceAndATypedNumberOnlyShowsTheSaveBar() {
        val select = runChange(base, """{"name":"starButton","type":"select-one","tagName":"SELECT","value":"favorite"}""", """{"ok":true,"message":"Saved."}""")
        assertTrue(select, select.contains("\"url\":\"/api/settings/star?key=k\"")); assertTrue(select, select.contains("starButton=favorite"))
        val typed = runChange(base, """{"name":"seconds","type":"number","value":"45"}""", """{"ok":true,"message":"Saved."}""")
        assertFalse("a typed number is not sent until Save", typed.contains("/api/settings/")); assertTrue("the Save bar appears", typed.contains("\"barHidden\":false"))
        val same = runChange(base, """{"name":"seconds","type":"number","value":"30"}""", """{"ok":true,"message":"Saved."}""")
        assertTrue("an unchanged value keeps the bar hidden", same.contains("\"barHidden\":true"))
    }

    @Test fun theRetryDelayDoublesFromFiveSecondsToTwoMinutes() {
        assertEquals("5000,10000,20000,40000,80000,120000,120000", view(base, "[1,2,3,4,5,6,7].map(v.retryDelay).join(',')"))
        assertEquals("true,false,false,false", view(base, "[v.staleBuild('a','b'),v.staleBuild('a','a'),v.staleBuild('','b'),v.staleBuild('a',undefined)].join(',')"))
        assertEquals("a count below one is treated as the first failure", "5000", view(base, "v.retryDelay(0)"))
    }

    /** Runs the page script with a connection the scenario controls, and returns what the scenario wrote with out(). */
    private fun runScenario(scenario: String): String {
        assumeTrue("Node.js is not installed", node != null)
        val html = FrameWeb.render(FrameWeb.State(emptyMap(), emptySet()), FrameApi.stateJson(base))
        val page = Regex("<script>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html).last().groupValues[1]
        val dir = kotlin.io.path.createTempDirectory("framepoll").toFile()
        try {
            val script = File(dir, "page.js").apply { writeText(page) }
            val json = File(dir, "state.json").apply { writeText(FrameApi.stateJson(base)) }
            val sections = File(dir, "sections.json").apply { writeText(FrameApi.sectionsJson()) }
            val program = """
                const fs=require('fs');const els={};const handlers={};const delays=[];const requests=[];const stateText=fs.readFileSync(process.argv[2],'utf8');let fetchMode='fail';
                function el(id){if(!els[id]){els[id]={id,dataset:{},style:{},className:'',_t:'',_h:'',hidden:false,elements:[],tabIndex:0,naturalWidth:0,src:'',
                  get textContent(){return this._t},set textContent(v){this._t=String(v)},get innerHTML(){return this._h},set innerHTML(v){this._h=String(v)},
                  setAttribute(){},getAttribute(){return null},addEventListener(){},focus(){},replaceWith(){},querySelectorAll(){return []},
                  querySelector(){return el(id+'>child')},getBoundingClientRect(){return {left:0,top:0,width:1,height:1}}};}return els[id];}
                const document={hidden:false,getElementById:id=>id==='frameState'?{textContent:stateText}:id==='frameSections'?{textContent:fs.readFileSync(process.argv[3],'utf8')}:el(id),
                  querySelector:q=>q.includes('option')?null:el('q:'+q),querySelectorAll:()=>[],addEventListener:(t,f)=>{(handlers['doc:'+t]=handlers['doc:'+t]||[]).push(f);},createElement:()=>el('created'),body:{appendChild(){}}};
                const window={getSelection:()=>null,open(){},addEventListener:(t,f)=>{(handlers['win:'+t]=handlers['win:'+t]||[]).push(f);},isSecureContext:false};
                const navigator={onLine:true};
                const posts=[];let postReply='{"ok":true,"message":"Done."}';let postOk=true;
                const fetchStub=(u,o)=>{requests.push(String(u));if(o&&o.method==='POST'){posts.push({url:String(u),body:String(o.body)});if(fetchMode==='fail')return Promise.reject(new Error('offline'));return Promise.resolve({ok:postOk,json:async()=>JSON.parse(postReply)});}return fetchMode==='fail'?Promise.reject(new Error('offline')):Promise.resolve({ok:true,json:async()=>JSON.parse(String(u).includes('diagnostics')?'{"ok":true,"diagnostics":"r"}':stateText)});};
                globalThis.FormData=class{constructor(f){return f.pairs||[];}};globalThis.DOMParser=class{parseFromString(t){const m=/<p>(.*?)<\/p>/.exec(t);return {querySelector:()=>m?{textContent:m[1]}:null};}};
                const submit=(pairs,button)=>{for(const f of handlers['doc:submit']||[])f({preventDefault(){},submitter:button,target:{pairs,elements:pairs.map(p=>({name:p[0]}))}});};
                const api=new Function('document','window','location','history','fetch','setTimeout','clearTimeout','navigator',fs.readFileSync(process.argv[1],'utf8')+';return {poll};')(
                  document,window,{search:'?key=k',hash:'',href:'https://x/?key=k'},{replaceState(){}},fetchStub,(f,ms)=>{delays.push(ms);return delays.length;},()=>{},navigator);
                delays.length=0;requests.length=0;
                const settle=async()=>{for(let i=0;i<20;i++)await new Promise(r=>setImmediate(r));};
                const message=()=>el('actionResult')._t;
                $scenario
            """.trimIndent()
            val process = ProcessBuilder(node, "-e", program, script.path, json.path, sections.path).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readText()
            assertEquals("node: $out", 0, process.waitFor())
            return out
        } finally { dir.deleteRecursively() }
    }

    @Test fun aLostConnectionIsRetriedWithGrowingDelaysAndRecoversAtOnce() {
        val out = runScenario("""
            (async()=>{const seen=[];for(let i=0;i<7;i++){await api.poll();seen.push(delays[delays.length-1]);}
              const last=message();fetchMode='ok';await api.poll();await settle();
              process.stdout.write(JSON.stringify({seen,last,after:message(),paced:delays.includes(15000)}));})();
        """.trimIndent())
        assertTrue(out, out.contains("\"seen\":[5000,10000,20000,40000,80000,120000,120000]")); assertTrue(out, out.contains("\"last\":\"Connection interrupted. Trying again in 2 min.\""))
        assertTrue("a good poll says so", out.contains("\"after\":\"Reconnected.\"")); assertTrue("and goes back to the normal pace", out.contains("\"paced\":true"))
    }

    @Test fun theOfflinePageDoesNotRetryAndReconnectsTheMomentTheConnectionReturns() {
        val out = runScenario("""
            (async()=>{navigator.onLine=false;await api.poll();const before={scheduled:delays.length,requests:requests.length,message:message()};
              navigator.onLine=true;fetchMode='ok';for(const f of handlers['win:online']||[])f();await settle();
              process.stdout.write(JSON.stringify({before,requestsAfter:requests.length}));})();
        """.trimIndent())
        assertTrue(out, out.contains("\"scheduled\":0,\"requests\":0")); assertTrue(out, out.contains("You are offline."))
        assertFalse("it asks again once the connection is back", out.contains("\"requestsAfter\":0"))
    }

    @Test fun aHiddenTabStopsPollingAndResumesWhenItIsShownAgain() {
        val out = runScenario("""
            (async()=>{document.hidden=true;fetchMode='ok';await api.poll();const hiddenRequests=requests.length;const hiddenScheduled=delays.length;
              document.hidden=false;for(const f of handlers['doc:visibilitychange']||[])f();await settle();
              process.stdout.write(JSON.stringify({hiddenRequests,hiddenScheduled,shownRequests:requests.length}));})();
        """.trimIndent())
        assertTrue(out, out.contains("\"hiddenRequests\":0,\"hiddenScheduled\":0")); assertFalse(out, out.contains("\"shownRequests\":0"))
    }

    @Test fun aButtonRunsItsActionThroughTheApiWithTheFormsFieldsAndShowsTheFramesReply() {
        val out = runScenario("""
            (async()=>{fetchMode='ok';postReply='{"ok":true,"message":"Refreshing the album."}';
              const button={name:'action',value:'sharedAlbum',disabled:false,setAttribute(){}};submit([['sharedLink','https://x/y'],['action','sharedAlbum']],button);await settle();
              process.stdout.write(JSON.stringify({posts,message:message(),disabled:button.disabled}));})();
        """.trimIndent())
        assertTrue(out, out.contains("\"url\":\"/api/action/sharedAlbum?key=k\"")); assertTrue(out, out.contains("\"body\":\"sharedLink=https%3A%2F%2Fx%2Fy\""))
        assertTrue(out, out.contains("\"message\":\"Refreshing the album.\"")); assertTrue("the button works again", out.contains("\"disabled\":false"))
    }

    @Test fun savePostsEachSectionWithAControlInTheFormWholeAndNothingElse() {
        val sections = sectionsLiteral
        assertEquals("settings/playback", view(base, "v.requestsFor($sections, 'save', [['seconds','45'],['crop','on'],['playbackSettings','1']], ['seconds','crop','playbackSettings'])[0].path"))
        assertEquals("seconds=45&crop=on", view(base, "v.requestsFor($sections, 'save', [['seconds','45'],['crop','on'],['playbackSettings','1']], ['seconds','crop','playbackSettings'])[0].body"))
        assertEquals("1", view(base, "v.requestsFor($sections, 'save', [['seconds','45']], ['seconds']).length"))
        assertEquals("action/refresh", view(base, "v.requestsFor($sections, 'refresh', [['action','refresh']], [])[0].path"))
    }

    @Test fun aRefusedRequestShowsTheFramesReasonWithoutBackingOff() {
        val out = runScenario("""
            (async()=>{fetchMode='ok';postReply='{"ok":false,"message":"Choose 10 to 300 seconds per photo."}';const button={name:'action',value:'save',disabled:false,setAttribute(){}};
              submit([['seconds','3']],button);await settle();
              process.stdout.write(JSON.stringify({message:message(),next:delays[delays.length-1]||0}));})();
        """.trimIndent())
        assertTrue(out, out.contains("\"message\":\"Choose 10 to 300 seconds per photo.\"")); assertFalse("a refusal is not a lost connection", out.contains("\"next\":5000"))
    }

    @Test fun aLostConnectionDuringAPressSaysSoAndBacksOff() {
        val out = runScenario("""
            (async()=>{fetchMode='fail';const button={name:'action',value:'next',disabled:false,setAttribute(){}};
              submit([],button);await settle();
              process.stdout.write(JSON.stringify({message:message(),next:delays[delays.length-1]}));})();
        """.trimIndent())
        assertTrue(out, out.contains("Could not confirm the request.")); assertTrue(out, out.contains("\"next\":5000"))
    }

    @Test fun aSecondPressWhileOneIsSendingIsIgnored() {
        val out = runScenario("""
            (async()=>{fetchMode='ok';const button={name:'action',value:'refreshAlbum',disabled:false,setAttribute(){}};
              submit([],button);submit([],button);await settle();
              process.stdout.write(JSON.stringify({count:posts.length}));})();
        """.trimIndent())
        assertTrue(out, out.contains("\"count\":1"))
    }

    @Test fun theHomeControlsOfferAFlagButtonThatRunsTheFlagAction() {
        val html = view(base, "v.playbackHtml(s)")
        assertTrue(html, html.contains("<button name=\"action\" value=\"flag\""))
        assertTrue("flag is an action the API runs", FrameApi.actions.contains("flag"))
        assertEquals("action/flag", view(base, "v.requestsFor($sectionsLiteral, 'flag', [['action','flag']], [])[0].path"))
    }
}
