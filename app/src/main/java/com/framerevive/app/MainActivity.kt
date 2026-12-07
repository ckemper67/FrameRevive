package com.framerevive.app

import android.app.Activity
import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val images = LatestPhotoExecutor()
    /** Scores old photos in the background on a thread of its own, at low priority, so it can never displace the work that prepares a slide. */
    private val scorer = Executors.newSingleThreadExecutor { r -> Thread(r, "photo-scorer").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val cacheLock = Any()
    private val preloader by lazy { PhotoPreloader<FramePhoto>({ it.id + it.url }, { cached(it).exists() }, { p, current -> ensureCached(p,current) }, { onPhotoArrived() }) }

    /**
     * Where the dates go. On each picture they label their own caption inside the photo; under the group they
     * form one row per distinct date, so a same-day group reads as a single date and a longer span as a list.
     */
    /** A slide's photos in the order they are read on screen: along each row in the language's direction, rows top to bottom. */
    private fun inReadingOrder(slide: FrameSlide): List<FramePhoto> {
        if (slide.mode == SlideMode.SINGLE) return slide.photos
        return runCatching {
            val d = resources.displayMetrics
            val placement = CollageLayout.place(d.widthPixels, d.heightPixels, slide.photos.map(::photoSize), fill = true)
            // The way the frame's language is read: left to right for most, right to left for Arabic and Hebrew.
            val rightToLeft = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            CollageLayout.readingOrder(placement.panels, rightToLeft).map { slide.photos[it] }
        }.getOrDefault(slide.photos)
    }

    private fun refreshCaption(slide: FrameSlide?) {
        val pattern = FrameCaption.DATE
        val grouped = prefs.getString("dateStyle",DATE_ON_PICTURE) == DATE_UNDER_GROUP
        val line = when {
            slide == null -> ""
            slide.mode == SlideMode.SINGLE -> slide.photos.firstOrNull()?.takeIf { it.dated }?.date()?.format(pattern).orEmpty()
            grouped -> FrameCaption.groupedDates(inReadingOrder(slide))
            else -> ""
        }
        caption.text = line
        caption.visibility = if (line.isNotEmpty() && prefs.getBoolean("date",true)) View.VISIBLE else View.GONE
    }

    /** Repaints a slide drawn with a placeholder, once per arrival, so a failed fetch cannot spin the UI. */
    private fun onPhotoArrived() {
        if(placeholderPhotos.isEmpty()) return
        val landed=placeholderPhotos.values.filter { cached(it).exists() }
        if(landed.isEmpty()) return
        placeholderPhotos.keys.removeAll(landed.map { it.id }.toSet())
        handler.post { if(!closed) lastSlide?.let { slideCause = "redisplay"; showSlide(it, fromHistory=true) } }
    }

    /** Records where the UI thread is stuck, so a freeze can be diagnosed from the controls page. */
    private fun startWatchdog() {
        val beat = object : Runnable {
            override fun run() { mainTick = System.currentTimeMillis(); handler.postDelayed(this, 2000) }
        }
        handler.post(beat)
        Thread {
            while(!closed) {
                runCatching { Thread.sleep(5000) }
                val age = System.currentTimeMillis() - mainTick
                if(age > 15000) mainStall = "blocked ${age/1000}s: " +
                    android.os.Looper.getMainLooper().thread.stackTrace.take(10).joinToString(" | ")
            }
        }.apply { isDaemon = true; name = "frame-watchdog"; start() }
    }
    /** Owns the queue and the choice of presentation. */
    private val chooser = SlideChooser().also { c -> c.log = { cat, type, fields -> events.emit(cat, type, fields) } }
    private val collageCadence get() = chooser.cadence
    private val placeholder by lazy { android.graphics.Bitmap.createBitmap(8,8,android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF20242B.toInt()) } }
    private val placeholderPhotos = java.util.concurrent.ConcurrentHashMap<String,FramePhoto>()
    /** Consecutive download failures and the time each photo may be tried again, with jittered backoff. */
    private val fetchAttempts = java.util.concurrent.ConcurrentHashMap<String,Int>()
    private val fetchRetryAt = java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val syncRetry = Runnable { if(!closed) startPass(AlbumReads.STALE_MS, evenIfAsleep = true) }
    private var syncAttempts = 0
    /** Photo ids with a cache file. Maintained as files are written, so planning never stats thousands of paths. */
    private val cachedIds: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    /** Photos shown and when; the album is played as a deck so coverage does not depend on luck. */
    private val playHistory = java.util.concurrent.ConcurrentHashMap<String, PlayRecord>()
    /** Perceptual hash per photo, from the same analysis copy the quality gate uses. */
    private val hashes = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val hashFile by lazy { File(filesDir,"photo-hashes.txt") }
    /** The md5 of every photo fetched, so a picture that is in both albums is not shown twice in a row. */
    private val duplicates = PictureDuplicates()
    /** Downloaded photos checked against the album's stated size, and how many disagreed about landscape or portrait. */
    private val sizeChecked = java.util.concurrent.atomic.AtomicInteger()
    private val sizeDisagreed = java.util.concurrent.atomic.AtomicInteger()
    private val md5File by lazy { File(filesDir,"photo-md5.txt") }
    @Volatile private var duplicatesSkipped = 0
    private var duplicateRun = 0
    private var misfitRun = 0
    private val historyFile by lazy { File(filesDir,"photo-history.json") }
    private val favorites = Favorites()
    private val favoritesFile by lazy { File(filesDir,"favorites.tsv") }
    private val savedCollages by lazy { SavedCollages(File(filesDir,"collages")) }
    /** The picture of the collage on screen, kept so that a star can save exactly what the owner sees. */
    @Volatile private var collageJpeg: ByteArray? = null
    private val favoriteLog = FavoriteLog()
    private val favoriteLogFile by lazy { File(filesDir,"favorites-shown.tsv") }
    private val pendingPlays = java.util.concurrent.atomic.AtomicInteger()
    private val historyWriter = Executors.newSingleThreadExecutor()
    @Volatile private var deckMs = 0L
    private val events by lazy { EventLog.shared(filesDir) }
    @Volatile private var similarSkipped = 0
    /** Album-wide burst picture, refreshed on the worker with the seasonal pool. */
    @Volatile private var burstEvents = 0
    @Volatile private var burstHeld = 0
    /** Album sorted newest capture first, prepared off the UI thread when the album is read. */
    @Volatile private var photosByRecency: List<FramePhoto> = emptyList()
    /** Seasonal candidates for the current day and window, computed on a worker: a calendar pass over the
     *  whole album costs about a third of a second on this frame and must not run while drawing. */
    @Volatile private var seasonalPhotos: List<FramePhoto> = emptyList()
    @Volatile private var seasonalKey = ""
    /** False when the playlist was built before the past-years pool was ready (just after a start); it is rebuilt as soon as the pool is. */
    private var builtWithSeasonal = true
    @Volatile private var seasonalRefreshFor = ""

    private fun seasonalKeyNow() = "${LocalDate.now()}|${prefs.getInt("memoryDays",14)}"

    private fun ensureSeasonal() {
        val key = seasonalKeyNow()
        if (seasonalKey == key || seasonalRefreshFor == key) return
        seasonalRefreshFor = key
        val snapshot = photos; val today = LocalDate.now(); val days = prefs.getInt("memoryDays",14)
        val built = dayIndexed?.takeIf { it.first === snapshot }?.second   // the worker's index of this catalog, if it is ready
        historyWriter.execute {
            seasonalPhotos = PhotoSelection.seasonal(snapshot, today, days, built ?: DayIndex(snapshot))
            // Bursts are a property of the album, not of a day, but the pass needs a sorted scan and so
            // belongs here rather than in the middle of drawing a slide.
            burstEvents = Bursts.events(photosByRecency.asReversed()).count { it.isBurst }
            seasonalKey = key
            handler.post { if (active && !closed && (playlist.size - index < 3 || !builtWithSeasonal)) rebuild() }
        }
    }
    @Volatile private var mainTick = System.currentTimeMillis()
    @Volatile private var mainStall = ""
    private val qualityScores = java.util.concurrent.ConcurrentHashMap<String, Float>()
    /** Per photo: mean, contrast, p10, p95, shadow share, highlight share, clipped share (see PhotoScore.details). Photos scored by an earlier build get them when rescored. */
    private val qualityDetails = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()
    @Volatile private var qualityDirty = false
    @Volatile private var qualityPending = 0
    @Volatile private var qualityMedianCache: Float? = null
    @Volatile private var qualityMedianKnown = false
    private var lastSlide: FrameSlide? = null
    /** A small picture of the collage or pair on screen (a single photo is read from the cache), and when it appeared. */
    @Volatile private var multiPreview: ByteArray? = null
    @Volatile private var shownAt = 0L
    private val network = Executors.newSingleThreadExecutor()
    private val syncing = AtomicBoolean(false)
    private val passRunning = AtomicBoolean(false)
    private val passLock = Any()
    private var passStartedAt = 0L
    /** A pass asked for while one was running; it starts when that one ends, as thorough as the most thorough ask. */
    private var passQueued = false
    private var passQueuedOlderThan: Long? = null
    private val priorityIds by lazy { LinkedHashSet(prefs.getStringSet("priorityIds", emptySet()).orEmpty()) }
    private lateinit var client: PrivatePhotosClient
    private lateinit var holidayBorder: HolidayBorderView
    private lateinit var image: FramePhotoView
    /** Set when a hand movement found the buttons asleep, until its key is released; that movement changes no picture. */
        private var waveSlide = 0
    private var waveSlideAt = 0L
    @Volatile private var photoLoading = false
    private lateinit var pausedBadge: TextView
    private lateinit var favoriteBadge: FavoriteBadgeView
    private lateinit var favoriteStars: FavoriteStarsView
    /** Where each picture of the collage or pair on screen sits, worked out with the render and read on the UI thread. */
    @Volatile private var tilePanels: List<CollageLayout.Panel> = emptyList()
    @Volatile private var tileScale = 1f
    private lateinit var pauseButton: Button
    @Volatile private var playbackPaused = false
    private val frontButtons = FrameButtons()
    private val holdStar = Runnable { performFrontAction(frontButtons.hold(android.os.SystemClock.elapsedRealtime())) }
    private lateinit var controls: LinearLayout
    private lateinit var status: TextView
    private lateinit var caption: TextView
    private lateinit var night: TextView
    private val prefs by lazy { getSharedPreferences("frame-settings", MODE_PRIVATE) }
    private var photos: List<FramePhoto> = emptyList()
        set(value) {
            field = value
            // The day index is built off the main thread whenever the catalog changes; planning asks for it through dayIndex().
            if (value.isNotEmpty()) indexer.execute { dayIndexed = value to DayIndex(value) }
        }
    private val indexer = Executors.newSingleThreadExecutor()
    @Volatile private var dayIndexed: Pair<List<FramePhoto>, DayIndex>? = null
    /** The index of the current catalog: the one the worker built, or, in the moment after a change, one built here. */
    private fun dayIndex(): DayIndex {
        val held = dayIndexed
        if (held != null && held.first === photos) return held.second
        return DayIndex(photos).also { dayIndexed = photos to it }
    }
    /**
     * The albums as synced and saved, in play order, before the favorites album is merged into [photos]. The list is replaced whole and never
     * changed in place; change it through [updateAlbums], which one thread at a time may do.
     */
    @Volatile private var albums = emptyList<SavedAlbum>()
    private val albumsLock = Any()
    /** Photos of removed albums whose play history is still kept, and the file that holds them. */
    @Volatile private var removedHistory = RemovedHistory()
    private val removedHistoryFile by lazy { File(filesDir, "removed-history.tsv") }
    /** The play order of the albums, which decides the album that keeps a photo two of them hold; the ids are random, so it cannot be read from the file names. */
    private val albumOrderFile by lazy { File(filesDir, "albums-order.txt") }
    private fun saveAlbumOrder() { runCatching { PrivatePhotosClient.writeAtomic(albumOrderFile, AlbumStore.orderText(albums.map { it.id }).toByteArray(Charsets.UTF_8)) } }
    private fun updateAlbums(change: (List<SavedAlbum>) -> List<SavedAlbum>) = synchronized(albumsLock) { albums = change(albums) }
    /** The second shared album ("Frame favorites"): its photos are favorites as they are. */
    @Volatile private var favoriteAlbum = emptyList<FramePhoto>()
    @Volatile private var favoriteAlbumLink = ""
    /** What opens a photo of each album in Google Photos, saved with the album and read back at start. */
    @Volatile private var favoriteAlbumShare: ShareLink? = null
    /** The pictures of the collage or pair on screen as shares of the image, for the page's click-through. */
    @Volatile private var tileRects: List<PhotoLinks.Tile> = emptyList()
    @Volatile private var favoriteAlbumTitle = ""
    @Volatile private var favoriteAlbumNote = ""
    /** The favorites album's size as Google reported it at the last read, to tell by the two-minute count check that it changed. -1 when unknown. */
    @Volatile private var favoriteAlbumCount = -1
    @Volatile private var favoritesReady = false
    @Volatile private var lastMerge = FavoriteAlbum.Merged(emptyList(), 0, 0)
    private val syncingFavorites = java.util.concurrent.atomic.AtomicBoolean(false)
    private val favoriteAlbumFile by lazy { File(filesDir, "favorites-album.json") }
    private var playlist by chooser::playlist
    private var day = LocalDate.now()
    private var index by chooser::index
    private val history = PhotoHistory<FrameSlide> { it.id }
    /** Stands for the favorites album in a pass over the albums; an album's own id is six characters, so it cannot be this. */
    private val FAVORITES_ITEM = "favorites"
    private val DATE_ON_PICTURE = "picture"
    private val DATE_UNDER_GROUP = "group"
    // Until albums can be added, the album that is read, checked and named on the page is the first one.
    private val albumId get() = albums.firstOrNull()?.sourceId.orEmpty()
    private val sharedLink get() = albums.firstOrNull()?.link.orEmpty()
    private var lastPhotoRecovery = 0L
    private val title get() = albums.firstOrNull()?.title ?: "FrameRevive"
    @Volatile private var generation = 0
    @Volatile private var active = false
    @Volatile private var closed = false
    private var displayed = false
    @Volatile private var sleeping = false
    private var failures = 0
    private var remote: FrameRemote? = null
    private val updater by lazy { FrameUpdater(this) }
    private var localName: FrameLocalName? = null
    private var stableUrl = ""
    private var controlsUntil = 0L
    private val buttonFade by lazy { ButtonFade(LedChip(this), { r, d -> handler.postDelayed(r, d) }, { r -> handler.removeCallbacks(r) }) }
    /** The front sensor, button lights, wave keys and front buttons together: every rule is in [FrontInput]; this carries out what it asks. */
    private val front by lazy {
        FrontInput(TSensorChip(this), object : FrontInput.Effects {
            override fun chipSwitched(proximity: Boolean, reason: String, result: String) {
                chipSwitchedAt = android.os.SystemClock.elapsedRealtime()
                events.emit("sensor", "mode", mapOf("to" to if (proximity) "proximity" else "gesture", "why" to "$reason: $result"))
            }
            override fun lights(proximity: Boolean) { if (proximity) buttonFade.down() else buttonFade.up() }
            override fun verdict(v: Verdict) {
                events.emit("gesture", "verdict", mapOf("verdict" to v.kind.name.lowercase(), "reason" to v.reason?.name?.lowercase(), "detail" to v.detail,
                    "keyCode" to v.keyCode, "rotation" to v.rotation, "action" to when { v.action > 0 -> "next"; v.action < 0 -> "previous"; else -> "none" },
                    "phase" to v.phase.name.lowercase(), "msSinceButton" to v.msSinceButton, "msSinceHand" to v.msSinceHand, "resolvesHold" to v.resolvesHold))
                if (v.kind == Verdict.Kind.ACT) performWave(v.action, v.keyCode)
            }
        }, Readiness {
            when {
                !prefs.getBoolean("gestures", true) -> "gestures off"
                !active || closed -> "not active"
                sleeping -> "sleeping"
                controls.visibility == View.VISIBLE -> "controls open"
                else -> null
            }
        }, { r, d -> handler.postDelayed(r, d) }, { r -> handler.removeCallbacks(r) }, { android.os.SystemClock.elapsedRealtime() })
    }
    /** When the chip last changed mode, to say how long after it each proximity reading came. */
    @Volatile private var chipSwitchedAt = 0L
    private var lastNearAtMs: Long? = null
    private val proximityHand by lazy {
        ProximityHand(this) { value, atMs, lateMs ->
            // Every reading, stamped with the time the sensor took it (`t`), how late it reached the app, the phase it landed in, the time
            // since the mode change and, for a far reading, how long the hand had been near: a hand that came at an odd time shows here.
            val near = ProximityHand.handPresent(value)
            val nearFor = if (!near) lastNearAtMs?.let { atMs - it } else null
            lastNearAtMs = if (near) atMs else null
            events.emit("sensor", "proximity", mapOf("value" to value, "lateMs" to lateMs, "phase" to front.phase.name.lowercase(),
                "msSinceSwitch" to atMs - chipSwitchedAt, "nearForMs" to nearFor), at = System.currentTimeMillis() - lateMs)
            front.reading(near, atMs)
        }
    }
    private var manageUrl = ""
    private var tlsFingerprint = ""
    @Volatile private var setupMessage = "Connect a Google Photos album link that opens without signing in."
    @Volatile private var albumSwitching = false
    /** What asked for the next slide change, for the log: the timer unless a caller says otherwise. Read and reset when the slide starts to load. */
    @Volatile private var slideCause = "timer"
    private val advance = Runnable { if (!playbackPaused) showNext() }
    private val hide = Runnable { if (displayed) controls.visibility = View.GONE }
    private val refresh = object : Runnable {
        override fun run() { startPass(AlbumReads.STALE_MS, evenIfAsleep = true); syncFavoriteAlbum(); handler.postDelayed(this, RefreshSchedule.INTERVAL_MS) }
    }
    // A round of each size check starts every two minutes; a failed attempt is retried a few times inside the round (see [CheckSchedule]), never by waiting longer.
    private val countCheck = object : Runnable {
        override fun run() { startPass(null); handler.postDelayed(this, CheckSchedule.ROUND_MS) }
    }
    private val clock = object : Runnable {
        override fun run() { updateHoliday(); checkSchedule(); handler.postDelayed(this, 30_000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playbackPaused = prefs.getBoolean("playbackPaused", false)
        // These now come from the event log; drop what older builds saved so there is one source.
        prefs.edit().remove("lastSyncError").remove("lastSyncErrorAt").remove("lastCountError").remove("lastPhotoError").remove("lastPhotoErrorAt")
            .remove("lastGesture").remove("lastGestureAt").remove("lastPowerEvent").remove("lastPowerEventAt").apply()
        events.emit("session", "start", mapOf("version" to runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull(), "api" to android.os.Build.VERSION.SDK_INT))
        Thread.getDefaultUncaughtExceptionHandler().let { previous ->
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching { events.emit("error", "uncaught", mapOf("class" to error.javaClass.name, "where" to error.stackTrace.firstOrNull()?.toString(), "thread" to thread.name)); events.flush() }
                previous?.uncaughtException(thread, error)
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        startBrightness().let { start -> window.attributes = window.attributes.apply { screenBrightness = start }; shownBrightness = start }
        enterFullscreen()
        client = PrivatePhotosClient(this)
        // The cache naming scheme changed; drop files named under the old one once.
        if(prefs.getString("cacheNaming","") != FrameCache.NAMING) {
            File(filesDir,"photo-cache").deleteRecursively()
            prefs.edit().putString("cacheNaming",FrameCache.NAMING).remove("cachedIds").apply()
        }
        cachedIds.addAll(prefs.getStringSet("cachedIds",emptySet()).orEmpty())
        // Read here, before the catalog, so the first playlist already knows what was shown lately and which photos are starred.
        val historyLoadStart = android.os.SystemClock.elapsedRealtime()
        run {
            playHistory.putAll(PhotoDeck.load(historyFile))
            favorites.load(favoritesFile)
            savedCollages.load()
            favoriteLog.load(favoriteLogFile)
            duplicates.load(md5File)
            favoritesReady = true
            handler.post { if (::favoriteBadge.isInitialized) updateFavoriteBadge() }
            // The catalog may have been read before the saved stars, so seed and hide un-starred ones now.
            if (favoriteAlbum.isNotEmpty()) network.execute { applyCombined() }
        }
        events.emit("session", "saved history loaded", mapOf("ms" to android.os.SystemClock.elapsedRealtime() - historyLoadStart, "history" to playHistory.size, "favorites" to favorites.ids.size))
        startWatchdog()
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        image = FramePhotoView(this).apply {
            gentleTransitions = prefs.getBoolean("gentleTransitions", true)
            blurredBackground = prefs.getBoolean("blurBackground", true)
            fillScreen = prefs.getBoolean("crop", true)
            contentDescription = "Photo slideshow. Tap for controls."
            setOnClickListener { showControls() }
        }
        root.addView(image, FrameLayout.LayoutParams(-1, -1))
        holidayBorder = HolidayBorderView(this)
        root.addView(holidayBorder, FrameLayout.LayoutParams(-1, -1))
        updateHoliday()
        caption = TextView(this).apply {
            textSize = 16f; setTextColor(Color.WHITE); setPadding(24, 12, 24, 12)
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
        }
        root.addView(caption, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        pausedBadge = TextView(this).apply {
            text = "Paused"; textSize = 16f; setTextColor(Color.WHITE)
            setBackgroundColor(0xBB15171B.toInt()); setPadding(18,10,18,10)
            visibility = if (playbackPaused) View.VISIBLE else View.GONE
        }
        root.addView(pausedBadge, FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.END).apply { setMargins(18,18,18,18) })
        favoriteBadge = FavoriteBadgeView(this).apply { visibility = View.GONE }
        favoriteStars = FavoriteStarsView(this)
        root.addView(favoriteStars, FrameLayout.LayoutParams(-1,-1))
        // The frame's original app shows its star 80 dp square, 20 dp from the corner, so the star box does too.
        val starSize = (80 * resources.displayMetrics.density).toInt()
        val starMargin = (20 * resources.displayMetrics.density).toInt()
        root.addView(favoriteBadge, FrameLayout.LayoutParams(starSize,starSize,Gravity.TOP or Gravity.END).apply { setMargins(starMargin,starMargin,starMargin,starMargin) })
        applyStarMode()
        controls = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.VERTICAL; setPadding(24, 20, 24, 20)
            setBackgroundColor(0xDD222222.toInt())
        }
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 20f; text = "FrameRevive — starting…" }
        controls.addView(status)
        // Seven buttons do not fit in one row on a portrait screen (the last ones, Close among them, ran off the edge), so
        // they are laid out in two rows, each button taking an equal share of the width and never wrapping its label.
        var buttons = LinearLayout(this)
        fun button(label: String, action: () -> Unit): Button {
            return Button(this).apply { text = label; maxLines = 1; setOnClickListener { action(); showControls() } }
                .also { buttons.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        }
        button("Previous") { slideCause = "controls"; showPrevious() }
        button("Next") { handler.removeCallbacks(advance); slideCause = "controls"; showNext() }
        pauseButton = button(if (playbackPaused) "Resume" else "Pause") { setPlaybackPaused(!playbackPaused, "controls") }
        button("Favorite") {
            val answer = favoriteSlide("controls")
            // A single photo shows its own star animation; only a refusal needs words.
            if ((lastSlide?.photos?.size ?: 1) > 1) android.widget.Toast.makeText(this, answer, android.widget.Toast.LENGTH_SHORT).show()
        }
        controls.addView(buttons)
        buttons = LinearLayout(this)
        button("Refresh") { startPass(0, evenIfAsleep = true) }
        button("Settings") { settings() }
        button("Close") { handler.post { hideControls() } }
        controls.addView(buttons)
        root.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        night = TextView(this).apply {
            setBackgroundColor(Color.BLACK); setTextColor(0xFF444444.toInt()); gravity = Gravity.CENTER
            text = "Sleeping · tap for settings"; visibility = View.GONE
            setOnClickListener { settings() }
        }
        root.addView(night, FrameLayout.LayoutParams(-1, -1))
        if (waitingForLight()) handler.postDelayed(lightTimeout, 5_000)
        setContentView(root)
        // Read before the catalog: reading the catalog builds the first playlist, which needs the scores and picture hashes to skip blurry, dark and similar photos.
        val savedLoadStart = android.os.SystemClock.elapsedRealtime()
        loadQualityScores(); loadHashes()
        events.emit("session", "saved quality loaded", mapOf("ms" to android.os.SystemClock.elapsedRealtime() - savedLoadStart, "scored" to qualityScores.size, "hashes" to hashes.size))
        try {
            val seed = File(filesDir, "album-seed.json")
            if (seed.exists()) {
                val seeded = AlbumStore.parse(seed.readText(), AlbumStore.LEGACY, recordedAlbumCount(AlbumStore.LEGACY))
                check(seeded.photos.isNotEmpty()) { "Photo index is empty." }
                saveAlbum(seeded); seed.delete()
            }
            if (filesDir.list().orEmpty().any { AlbumStore.idOf(it) != null }) {
                loadAlbums()
                resolveShares()
            }
            status.text = "$title · ${photos.size} photos\nNewest photos + this time in past years"
        } catch (e: Exception) { status.text = "Setup needs attention: ${safeMessage(e)}" }
        try {
            val token = prefs.getString("managementKey", null)?.takeIf { prefs.getBoolean("httpsManagement", false) } ?: java.util.UUID.randomUUID().toString().replace("-", "").also {
                check(prefs.edit().putString("managementKey", it).putBoolean("httpsManagement", true).commit())
            }
            val ip = java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()).flatMap {
                java.util.Collections.list(it.inetAddresses)
            }.firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: "frame-ip"
            manageUrl = "https://$ip:8765/?key=$token"
            val hostname = prefs.getString("localHostname", null) ?: "framerevive-${java.util.UUID.randomUUID().toString().take(8)}.local".also {
                prefs.edit().putString("localHostname", it).apply()
            }
            stableUrl = "https://$hostname:8765/?key=$token"
            val tls = FrameTls(this, hostname, runCatching { java.net.InetAddress.getByName(ip).address }.getOrNull())
            tlsFingerprint = tls.fingerprint
            localName = FrameLocalName(this, hostname)
            val addressPanel = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0,16,0,0) }
            val qr = ImageView(this).apply {
                setImageBitmap(FrameQr.bitmap(stableUrl)); contentDescription = "Scan for private web controls"
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            addressPanel.addView(qr, LinearLayout.LayoutParams(240,240))
            addressPanel.addView(TextView(this).apply {
                text = "Web controls — scan with your phone\n$stableUrl\n\nKeep this link private. Verify HTTPS pairing before trusting a new certificate.\nCertificate SHA-256:\n$tlsFingerprint"
                textSize = 13f; setPadding(20,0,0,0); setTextColor(Color.LTGRAY)
            }, LinearLayout.LayoutParams(0,-2,1f))
            controls.addView(addressPanel)
            remote = FrameRemote(token, { remotePage() }, tls.listen(8765), upload = { input, length -> updater.receive(input, length) }, image = { currentImage() }, saved = { id -> savedCollages.picture(id) }, certificate = { tls.certificate.encoded },
                icon = { name -> runCatching { assets.open(name).use { it.readBytes() } }.getOrNull() },
                log = { diagnosticsReport() + "\n\n" + events.lines().joinToString("\n") + "\n" },
                onRejected = { description -> events.emit("api", "rejected", mapOf("what" to description)) },
                api = { method, route, fields -> FrameApi.handle(method, route, fields, { apiSnapshot() }, diagnostics = { diagnosticsReport() }, apply = { f ->
                    try { FrameApi.Outcome(true, applyRemote(f, throwFailures = true)) } catch (e: Exception) { FrameApi.Outcome(false, FrameApi.failureMessage(e)) }
                }).also { reply -> FrameApi.logLine(method, route, fields, reply.status, reply.json)?.let { line ->
                    events.emit("api", "request", mapOf("what" to line)) } }
                    .let { it.status to it.json } })
        } catch (_: Exception) { status.append("\nPhone management could not start.") }
        FramePower.schedule(this)
        // The catalog on disk is already loaded: wait out what is left of the hour since the last good read instead of reading the
        // whole album again at every start. The count check below still starts a read at once when the album has changed.
        handler.postDelayed(refresh, RefreshSchedule.firstDelay(System.currentTimeMillis(), prefs.getLong("lastSuccessfulSync", 0L), photos.isNotEmpty()))
        handler.postDelayed(countCheck, 120_000)
        handler.post(clock)
    }

    /** The size an album's file does not carry, as the build before this one kept it: in the preferences, for the one album it had. */
    private fun recordedAlbumCount(id: String): Int? = if (id == AlbumStore.LEGACY && prefs.contains("fullAlbumCount")) prefs.getInt("fullAlbumCount", 0) else null

    private fun loadAlbums() {
        removedHistory = runCatching { RemovedHistory.parse(removedHistoryFile.readText()) }.getOrDefault(RemovedHistory())
        val loaded = AlbumStore.loadAll(filesDir, runCatching { AlbumStore.parseOrder(albumOrderFile.readText()) }.getOrNull(), ::recordedAlbumCount)
        check(loaded.any { it.photos.isNotEmpty() }) { "Photo index is empty." }
        albums = loaded
        val newest = loaded.maxOf { it.syncedAt }
        if (newest > prefs.getLong("lastSuccessfulSync", 0)) prefs.edit().putLong("lastSuccessfulSync", newest).apply()
        if (loaded.first().link.isNotBlank()) client = PrivatePhotosClient(this, anonymous = true)
        else runCatching { client.loadSavedSession() }
        // Cached catalog path: prepare the recency order here too, off the rebuild, or the deck sorts
        // 15,000 photos on the UI thread every time the frame starts.
        loadFavoriteAlbum()
        val combined = combine(loaded)
        photosByRecency = combined.byRecency
        photos = combined.photos; rebuild()
    }

    private class Combined(val photos: List<FramePhoto>, val byRecency: List<FramePhoto>)

    /**
     * The photos playback works from: the albums as one pool (see [AlbumPool]) and the favorites album, with the twins of live favorites
     * left out. Seeds the favorites album's photos as favorites once the saved stars are read (so an un-starred one is
     * not seeded back). Sorts the pool once, so it belongs on a worker thread.
     */
    private fun combine(albums: List<SavedAlbum>): Combined {
        if (favoritesReady && favoriteAlbum.isNotEmpty() && favorites.seed(favoriteAlbum.map { it.id }, System.currentTimeMillis()) > 0) saveFavorites()
        val pooled = AlbumPool.merge(albums.map { Album(it.title, it.photos, it.weight) })
        val merged = FavoriteAlbum.merge(pooled.photos, favoriteAlbum.map { if (it.source == AlbumPool.FAVORITE_SOURCE) it else it.copy(source = AlbumPool.FAVORITE_SOURCE) }, favorites.vetoed)
        lastMerge = merged
        return Combined(merged.photos, merged.photos.sortedByDescending { it.takenMs })
    }

    /** Rebuilds the playback pool after the favorites album or the stars changed. Runs on the network thread. */
    private fun applyCombined() {
        val current = albums
        if (current.isEmpty()) return
        val combined = combine(current)
        handler.post { if (!closed) { photosByRecency = combined.byRecency; photos = combined.photos; rebuild(); planPreloads() } }
    }

    private fun loadFavoriteAlbum() {
        runCatching {
            if (!favoriteAlbumFile.exists()) return
            val json = JSONObject(favoriteAlbumFile.readText())
            val rows = json.getJSONArray("photos")
            favoriteAlbum = (0 until rows.length()).map { i ->
                val p = rows.getJSONObject(i)
                PhotoJson.read(p)
            }
            favoriteAlbumLink = json.optString("link"); favoriteAlbumTitle = json.optString("title"); favoriteAlbumCount = json.optInt("itemCount", -1)
            favoriteAlbumShare = json.optString("shareBase").takeIf { it.isNotBlank() }?.let { ShareLink(it, json.optString("shareKey")) }
        }
    }

    /** Reads the favorites album like the main one, without cookies. An empty link disconnects it. */
    private fun syncFavoriteAlbum(link: String = favoriteAlbumLink) {
        if (link.isBlank() || !syncingFavorites.compareAndSet(false, true)) return
        network.execute {
            try {
                val shared = PrivatePhotosClient(this, anonymous = true).syncShared(link) { }
                val rows = JSONArray()
                shared.photos.forEach { p -> rows.put(PhotoJson.write(p)) }
                PrivatePhotosClient.writeAtomic(favoriteAlbumFile, JSONObject().put("link", link).put("title", shared.title).put("photos", rows)
                    .put("shareBase", shared.share?.base.orEmpty()).put("shareKey", shared.share?.key.orEmpty())
                    .put("syncedAt", System.currentTimeMillis()).put("itemCount", shared.itemCount ?: shared.photos.size).toString().toByteArray(Charsets.UTF_8))
                favoriteAlbumLink = link; favoriteAlbumTitle = shared.title; favoriteAlbum = shared.photos; favoriteAlbumNote = ""
                favoriteAlbumCount = shared.itemCount ?: shared.photos.size
                prefs.edit().putLong("lastFavoriteSync", System.currentTimeMillis()).apply()
                favoriteAlbumShare = shared.share
                applyCombined()
            } catch (e: Exception) {
                favoriteAlbumNote = "Could not read the favorites album: ${safeMessage(e)} The last list stays in use."
            } finally { syncingFavorites.set(false) }
        }
    }

    private fun disconnectFavoriteAlbum() {
        favoriteAlbumFile.delete()
        favoriteAlbum = emptyList(); favoriteAlbumLink = ""; favoriteAlbumTitle = ""; favoriteAlbumNote = ""; favoriteAlbumShare = null
        lastMerge = FavoriteAlbum.Merged(emptyList(), 0, 0)
        network.execute { applyCombined() }
    }

    private fun saveAlbum(album: SavedAlbum) = PrivatePhotosClient.writeAtomic(File(filesDir, AlbumStore.fileName(album.id)), AlbumStore.toJson(album).toString().toByteArray(Charsets.UTF_8))
    /** Writes the play history off the UI thread; the file holds one short row per photo. */
    private fun flushHistory() {
        pendingPlays.set(0)
        val now = System.currentTimeMillis()
        val expired = removedHistory.expired(now)
        if (expired.size != removedHistory.size) { removedHistory = expired; runCatching { PrivatePhotosClient.writeAtomic(removedHistoryFile, expired.text().toByteArray(Charsets.UTF_8)) } }
        val albumIds = photos.map { it.id }.toSet() + removedHistory.kept(now)
        val snapshot = PhotoDeck.pruned(playHistory, albumIds)
        historyWriter.execute { runCatching { PhotoDeck.save(historyFile, snapshot) } }
    }

    /** The collage themes switched on, one checkbox each; every theme is on until the owner turns it off. */
    private fun enabledThemes(): Set<String> = CollageThemes.all.filter { prefs.getBoolean("collageTheme_${it.id}", true) }.map { it.id }.toSet()
        .ifEmpty { setOf(CollageThemes.DAY.id) }

    private fun awakeHours() = FrameSchedule.awakeHours(prefs.getBoolean("schedule", false),
        LocalTime.parse(prefs.getString("sleepStart", "22:00")), LocalTime.parse(prefs.getString("sleepEnd", "07:00")))
    /** Photos one plan lines up: an awake day's worth at the current pace, with a margin. */
    private fun plannedSlots() = PlaybackEngine.plannedSlots(prefs.getInt("seconds",30), awakeHours())
    private fun favoriteShare() = FavoriteShare.of(prefs.getString("favoriteShare", null))
    private fun cycleSettings(): CycleSettings {
        val recentPercent = prefs.getInt("recentPercent",50)
        // With Show Pair on, the plan puts photos that would not fill the screen into pairs, side by side.
        val pairs = prefs.getBoolean("pairs",true)
        val screen = resources.displayMetrics
        return CycleSettings(PlaybackEngine.roundSizeFor(plannedSlots(), recentPercent), prefs.getInt("memoryDays",14), recentPercent,
            Recency.of(prefs.getString("recencyBias",null)), favoriteShare().percent,
            frameWidth = if (pairs) screen.widthPixels else 0, frameHeight = if (pairs) screen.heightPixels else 0)
    }

    private fun rebuild() {
        day = LocalDate.now()
        builtWithSeasonal = seasonalKey == seasonalKeyNow()
        val cycle = PlaybackEngine.buildCycle(photos, day, cycleSettings(),
            playHistory, photosByRecency.ifEmpty { photos.sortedByDescending { it.takenMs } }, seasonalPhotos,
            hashes, { qualityScores[it.id] }, priorityIds, keep = sharpnessGate(), favorites = favorites.ids,
            albums = AlbumWeights(albums.map { it.weight }, System.currentTimeMillis()))
        deckMs = cycle.deckNanos/1_000_000
        events.emit("deck", "built", mapOf("total" to photos.size, "plan" to cycle.playlist.size, "ms" to deckMs, "similarSkipped" to cycle.similarSkipped, "burstHeld" to cycle.burstHeld,
            "sharpness" to prefs.getString("skipBlurry", null), "median" to qualityMedian(), "scored" to qualityScores.size, "withDetails" to qualityDetails.size))
        ensureSeasonal()
        similarSkipped += cycle.similarSkipped
        burstHeld = cycle.burstHeld
        chooser.load(cycle.playlist, photosByRecency.take(PlaybackEngine.RECENT_COLLAGE_POOL).map { it.id }.toSet(), cycle.excluded)
        preloader.clear()
    }
    /**
     * One pass over every album and then the favorites album, one at a time: each gets the cheap size check, and an album whose size changed, that has never
     * been read, or whose last read is older than [olderThanMs] is read in full before the pass goes on (null asks for size changes only, 0 for every album).
     * A pass asked for while one runs waits for it. The size checks wake a sleeping frame's network only when [evenIfAsleep].
     */
    private fun startPass(olderThanMs: Long?, evenIfAsleep: Boolean = false) {
        if (closed || (!evenIfAsleep && (!active || sleeping))) return
        synchronized(passLock) {
            // A pass that has gone half an hour without ending is taken to be stuck, and this one goes ahead.
            if (!passRunning.compareAndSet(false, true) && System.currentTimeMillis() - passStartedAt < 30 * 60_000L) {
                passQueuedOlderThan = if (passQueued) listOfNotNull(passQueuedOlderThan, olderThanMs).minOrNull() else olderThanMs
                passQueued = true
                return
            }
            passStartedAt = System.currentTimeMillis()
        }
        val items = albums.filter { it.link.isNotBlank() }.map { it.id } + (if (favoriteAlbumLink.isNotBlank()) listOf(FAVORITES_ITEM) else emptyList())
        SerialPass(items, { item, next -> if (item == FAVORITES_ITEM) checkFavorites(evenIfAsleep, next) else checkAlbum(item, olderThanMs, evenIfAsleep, next) }, {
            var again = false; var againOlderThan: Long? = null
            synchronized(passLock) { again = passQueued; againOlderThan = passQueuedOlderThan; passQueued = false; passQueuedOlderThan = null; passRunning.set(false) }
            if (again) handler.post { startPass(againOlderThan, evenIfAsleep = true) }
        }).start()
    }

    private val checkRound by lazy { CheckRound(network = { network.execute(it) }, later = { ms, job -> handler.postDelayed(job, ms) }) }

    /** The size check of one album, and its read when it is due; [next] runs once the album is dealt with, however that went. */
    private fun checkAlbum(id: String, olderThanMs: Long?, evenIfAsleep: Boolean, next: () -> Unit) {
        val album = albums.firstOrNull { it.id == id } ?: return next()
        val label = if (id == AlbumStore.LEGACY) "main" else id
        val wanted = { !closed && (evenIfAsleep || (active && !sleeping)) && albums.any { it.id == id && it.link == album.link } }
        // Never read, or every album asked for: no size check is needed to know.
        if (AlbumReads.wanted(album.itemCount, album.syncedAt, null, System.currentTimeMillis(), olderThanMs)) { handler.post { readAlbum(id, album.link, next) }; return }
        var handedOn = false
        checkRound.start(
            stillWanted = wanted,
            work = { PrivatePhotosClient(this, anonymous = true).sharedCount(album.link) },
            onSuccess = { count ->
                handedOn = true
                events.emit("sync", "count_check", mapOf("album" to label, "observed" to count, "known" to album.itemCount))
                prefs.edit().putLong("lastCountCheck", System.currentTimeMillis()).putInt("observedCount", count ?: -1).apply()
                handler.post {
                    val current = albums.firstOrNull { it.id == id }
                    if (wanted() && current != null && AlbumReads.wanted(current.itemCount, current.syncedAt, count, System.currentTimeMillis(), olderThanMs)) readAlbum(id, current.link, next) else next()
                }
            },
            onGiveUp = { e ->
                handedOn = true
                events.emit("sync", "count_error", mapOf("album" to label, "what" to FrameDiagnostics.errorSummary(safeMessage(e)), "message" to safeMessage(e)))
                prefs.edit().putLong("lastCountCheck", System.currentTimeMillis()).apply()
                handler.post { next() }
            },
            finished = { if (!handedOn) handler.post { next() } })
    }

    /** The same cheap size check for the favorites album: a changed size starts a read of it, so a photo added there shows up within minutes. */
    private fun checkFavorites(evenIfAsleep: Boolean, next: () -> Unit) {
        val source = favoriteAlbumLink
        if (source.isBlank() || syncingFavorites.get()) return next()
        var handedOn = false
        checkRound.start(
            stillWanted = { !closed && (evenIfAsleep || (active && !sleeping)) && favoriteAlbumLink == source && !syncingFavorites.get() },
            work = { PrivatePhotosClient(this, anonymous = true).sharedCount(source) },
            onSuccess = { count ->
                handedOn = true
                prefs.edit().putLong("lastFavoriteCountCheck", System.currentTimeMillis()).apply()
                handler.post { if (!closed && favoriteAlbumLink == source && count != null && count != favoriteAlbumCount) syncFavoriteAlbum(); next() }
            },
            onGiveUp = { handedOn = true; handler.post { next() } }, // The hourly read still runs; the next pass is two minutes away whatever happens here.
            finished = { if (!handedOn) handler.post { next() } })
    }
    private fun hideControls() { controlsUntil = 0; controls.visibility = View.GONE; handler.removeCallbacks(hide) }
    private fun showControls() { controlsUntil = android.os.SystemClock.uptimeMillis() + 30_000; controls.visibility = View.VISIBLE; handler.removeCallbacks(hide); handler.postDelayed(hide, 30_000) }

    private fun scheduleAdvance(delay: Long) {
        handler.removeCallbacks(advance)
        if (!playbackPaused && active && !sleeping && !closed) handler.postDelayed(advance, delay)
    }
    /** [source] says what asked for it (the Pause button on the controls, the front Star button, the web page), for the log. */
    private fun setPlaybackPaused(paused: Boolean, source: String) {
        events.emit("playback", if (paused) "paused" else "resumed", mapOf("source" to source))
        playbackPaused = paused
        if (paused && displayed) { image.finishTransition(); generation++; setPhotoLoading(false) }
        prefs.edit().putBoolean("playbackPaused", paused).apply()
        pausedBadge.visibility = if (paused) View.VISIBLE else View.GONE
        pauseButton.text = if (paused) "Resume" else "Pause"
        handler.removeCallbacks(advance)
        if (!paused) { scheduleAdvance(prefs.getInt("seconds",30) * 1000L); planPreloads() }
    }
    /** What a short press of the front Star button does, from the Star button setting; pausing stays the default. */
    private fun applyStarMode() {
        frontButtons.shortPress = if (prefs.getString("starButton", "pause") == "favorite") FrameButtons.Action.TOGGLE_FAVORITE else FrameButtons.Action.TOGGLE_PAUSE
    }

    /**
     * Stars the photo on screen, or removes its star. The slide is read when the press arrives, so a press during a
     * transition applies to the photo the owner was looking at. A collage or pair has several pictures and is not
     * starred picture by picture: it is saved whole, as a collage, and comes back as one (a pair is a two picture collage).
     */
    private fun favoriteSlide(source: String): String {
        val slide = lastSlide ?: return "No photo is on screen yet."
        val answer = if (slide.photos.size == 1) toggleFavorite(slide.photos[0]) else toggleSavedCollage(slide)
        events.emit("favorite", "press", mapOf("source" to source, "mode" to slide.mode.name, "answer" to answer, "paused" to playbackPaused))
        return answer
    }

    /**
     * Saves the collage or pair on screen as a favorite, with its picture, or removes it when it is already saved. A collage's
     * picture is made when it is shown; a pair's is made now, from a copy of what is on screen, so showing a pair stays as quick
     * as it was.
     */
    private fun toggleSavedCollage(slide: FrameSlide): String {
        val ids = slide.photos.map { it.id }
        val kind = if (slide.pair) "Pair" else "Collage"
        savedCollages.find(ids)?.let { savedCollages.delete(it.id); handler.post { showFavoriteChange(false) }; return "$kind removed from favorites." }
        if (slide.pair) {
            handler.post {
                val copy = if (lastSlide === slide) image.snapshot() else null
                if (copy == null) { events.emit("favorite", "pair_not_saved", mapOf("reason" to "slide_changed")); return@post }
                // A thread of its own: the network thread can be busy with an album read for minutes.
                Thread {
                    val jpeg = runCatching { fullJpeg(copy) }.getOrNull()
                    copy.recycle()
                    if (jpeg == null) { events.emit("favorite", "pair_not_saved", mapOf("reason" to "encode_failed")); return@Thread }
                    savedCollages.save(ids, jpeg, System.currentTimeMillis())
                    handler.post { showFavoriteChange(true) }
                }.apply { isDaemon = true; name = "save-pair"; start() }
            }
            return "Pair saved as a favorite collage."
        }
        val jpeg = collageJpeg ?: return "This collage cannot be saved yet."
        savedCollages.save(ids, jpeg, System.currentTimeMillis())
        handler.post { showFavoriteChange(true) }
        return "Collage saved as a favorite."
    }

    private fun toggleFavorite(photo: FramePhoto): String {
        val on = favorites.toggle(photo.id, System.currentTimeMillis())
        saveFavorites()
        // A photo from the favorites album leaves the pool when un-starred and returns when starred again.
        if (favoriteAlbum.any { it.id == photo.id }) network.execute { applyCombined() }
        handler.post { showFavoriteChange(on) }
        return if (on) "Added to favorites." else "Removed from favorites."
    }

    /** The gold star on a favorite while it is on screen; a collage or pair has its stars on the favorite's own tile instead. */
    private fun updateFavoriteBadge() {
        if (!::favoriteBadge.isInitialized) return
        val slide = lastSlide
        val starred = slide?.photos?.any { favorites.isFavorite(it.id) } == true
        updateTileStars()
        favoriteBadge.rest(starred && (slide?.photos?.size ?: 1) == 1)
    }

    private fun updateTileStars() {
        if (!::favoriteStars.isInitialized) return
        val slide = lastSlide
        val panels = tilePanels
        favoriteStars.show(
            if (slide == null || slide.photos.size < 2 || panels.size != slide.photos.size) emptyList()
            else FavoriteStars.spots(panels, slide.photos, favorites::isFavorite, tileScale,
                min = 16f * resources.displayMetrics.scaledDensity, max = 40f * resources.displayMetrics.scaledDensity))
    }

    /** Shows what a toggle did in the corner, as the frame's original app does, then goes back to the resting state. */
    private fun showFavoriteChange(added: Boolean) {
        if (!::favoriteBadge.isInitialized) return
        updateTileStars()
        if (added) favoriteBadge.showAdded { updateFavoriteBadge() } else favoriteBadge.showRemoved { updateFavoriteBadge() }
    }


    /**
     * An album saved before its page address was kept has no Google Photos link until a full read finishes, which takes
     * minutes on this frame. Look the address up now instead: one small request per album, on a thread of its own so it
     * does not wait behind that read.
     */
    private fun resolveShares() {
        val missing = albums.filter { it.link.isNotBlank() && it.share == null }
        val favorites = favoriteAlbumLink.takeIf { it.isNotBlank() && favoriteAlbumShare == null }
        if (missing.isEmpty() && favorites == null) return
        Thread {
            for (album in missing) runCatching { PrivatePhotosClient(this, anonymous = true).shareFor(album.link) }.getOrNull()?.let { found ->
                updateAlbums { list -> list.map { if (it.id == album.id && it.link == album.link && it.share == null) it.copy(share = found) else it } }
            }
            favorites?.let { link -> runCatching { PrivatePhotosClient(this, anonymous = true).shareFor(link) }.getOrNull()?.let { if (favoriteAlbumLink == link && favoriteAlbumShare == null) favoriteAlbumShare = it } }
        }.apply { isDaemon = true; name = "share-links"; start() }
    }

    /** The frame's own stars the favorites album does not contain yet, as `address<TAB>date` lines for the controls page. */
    private fun starsNotInGoogle(): Pair<Int, String> {
        val stars = favorites.frameStars()
        if (stars.isEmpty()) return 0 to ""
        val wanted = stars.mapTo(HashSet()) { it.first }
        val byId = photos.asSequence().filter { it.id in wanted }.associateBy { it.id }
        val pending = FavoritesInGoogle.pending(stars, byId, favoriteAlbum)
        val lines = pending.joinToString("\n") { p ->
            (PhotoLinks.url(p.photo.id) ?: "") + "\t" + (if (p.photo.dated) p.photo.date().format(FrameCaption.DATE) else "Undated")
        }
        return stars.size to lines
    }

    /** Where on the current picture each photo opens in Google Photos, for the controls page. */
    private fun photoTiles(): String {
        val slide = lastSlide ?: return ""
        val tiles = if (slide.photos.size == 1) PhotoLinks.whole(slide.photos[0].id) else tileRects.takeIf { it.size == slide.photos.size } ?: return ""
        return PhotoLinks.lines(tiles) { id -> PhotoLinks.url(id) }
    }


    private fun saveFavorites() {
        val text = favorites.export()
        historyWriter.execute { runCatching { Favorites.write(favoritesFile, text) } }
    }

    private fun performFrontAction(action: FrameButtons.Action) {
        when (action) {
            FrameButtons.Action.NEXT -> { slideCause = "plus button"; showNext() }
            FrameButtons.Action.PREVIOUS -> { slideCause = "minus button"; showPrevious() }
            FrameButtons.Action.TOGGLE_PAUSE -> setPlaybackPaused(!playbackPaused, "star button")
            FrameButtons.Action.TOGGLE_FAVORITE -> favoriteSlide("star button")
            FrameButtons.Action.CONTROLS -> showControls()
            FrameButtons.Action.NONE -> Unit
        }
    }

    private fun settings() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 12, 24, 12) }
        fun field(label: String, value: String): EditText {
            layout.addView(TextView(this).apply { text = label })
            return EditText(this).apply { setText(value); isSingleLine = true; layout.addView(this) }
        }
        val start = field("Sleep from (24-hour HH:mm)", prefs.getString("sleepStart", "22:00")!!)
        val end = field("Wake at (24-hour HH:mm)", prefs.getString("sleepEnd", "07:00")!!)
        val seconds = field("Seconds per photo (10–300)", prefs.getInt("seconds", 30).toString())
        val brightness = field("Daytime brightness (5–100 percent)", prefs.getInt("brightness",55).toString())
        val enabled = CheckBox(this).apply { text = "Enable nightly sleep schedule"; isChecked = prefs.getBoolean("schedule", false) }
        val crop = CheckBox(this).apply { text = "Fill screen (crop a photo when that takes at most 30% off)"; isChecked = prefs.getBoolean("crop", true) }
        val blur = CheckBox(this).apply { text = "Blurred background (when not filling screen)"; isChecked = prefs.getBoolean("blurBackground", true) }
        val date = CheckBox(this).apply { text = "Show photo date"; isChecked = prefs.getBoolean("date", true) }
        val hand = CheckBox(this).apply { text = "Hand gestures: left for next, right for previous"; isChecked = prefs.getBoolean("gestures", true) }
        val pairs = CheckBox(this).apply { text = "Show pairs: two photos of the opposite orientation fill the frame"; isChecked = prefs.getBoolean("pairs", true) }
        layout.addView(enabled); layout.addView(crop); layout.addView(blur); layout.addView(date); layout.addView(pairs); layout.addView(hand)
        layout.addView(TextView(this).apply { text = "Checks your album hourly. " + if (FramePower.hasScreenControl(this@MainActivity)) "Sleep turns the display off and schedules automatic wake." else "Sleep dims to black until screen control is enabled." })
        val dialog = AlertDialog.Builder(this).setTitle("FrameRevive settings").setView(layout).setNegativeButton("Cancel", null).setPositiveButton("Save", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try {
                    val a = LocalTime.parse(start.text.toString().trim()); val b = LocalTime.parse(end.text.toString().trim())
                    require(a != b) { "Sleep and wake times must differ." }
                    val sec = seconds.text.toString().toInt(); require(sec in 10..300) { "Choose 10–300 seconds." }
                    val light = brightness.text.toString().toInt(); require(light in 5..100) { "Choose 5–100 percent brightness." }
                    val wasSleeping = FramePower.shouldSleep(this) || sleeping
                    val plannedBefore = plannedSlots()
                    prefs.edit().putString("sleepStart", a.toString()).putString("sleepEnd", b.toString())
                        .putBoolean("schedule", enabled.isChecked).putBoolean("crop", crop.isChecked).putBoolean("blurBackground",blur.isChecked)
                        .putBoolean("date", date.isChecked).putBoolean("gestures",hand.isChecked).putInt("seconds", sec).putInt("brightness",light)
                        .putBoolean("pairs",pairs.isChecked).apply()
                    image.blurredBackground = blur.isChecked
                    image.fillScreen = crop.isChecked
                    caption.visibility = if (date.isChecked) View.VISIBLE else View.GONE
                    FramePower.schedule(this); checkSchedule(wakeFromSchedule = wasSleeping); dialog.dismiss()
                    // A new pace needs a plan of a different size.
                    if (plannedSlots() != plannedBefore) { rebuild(); planPreloads() }
                } catch (e: Exception) { Toast.makeText(this, e.message ?: "Use HH:mm times.", Toast.LENGTH_LONG).show() }
            }
        }
        dialog.show()
    }

    private fun checkSchedule(force: Boolean = false, wakeFromSchedule: Boolean = false) {
        val now = LocalTime.now()
        val start = LocalTime.parse(prefs.getString("sleepStart", "22:00"))
        val end = LocalTime.parse(prefs.getString("sleepEnd", "07:00"))
        val shouldSleep = prefs.getBoolean("schedule", false) && FrameSchedule.isSleeping(now, start, end)
        // Always restore our own daytime level; the abandoned ambient-light service
        // can leave Android's global automatic brightness at its minimum overnight.
        val level = if (shouldSleep) 0f else startBrightness()
        window.attributes = window.attributes.apply { screenBrightness = level }; shownBrightness = if (shouldSleep) null else level
        // Updating brightness does not wake a display locked by DevicePolicyManager.
        // Capture the old schedule when saving, including while the activity is paused.
        if (!shouldSleep && (sleeping || wakeFromSchedule) && !getSystemService(android.os.PowerManager::class.java).isInteractive) {
            FramePower.record(this, "Display wake requested after leaving scheduled sleep")
            FramePower.wake(this)
        }
        if (shouldSleep == sleeping) {
            if (force && shouldSleep) FramePower.sleep(this)
            return
        }
        sleeping = shouldSleep
        if (sleeping) front.sleep() else front.wake()
        night.visibility = if (sleeping) View.VISIBLE else View.GONE
        handler.removeCallbacks(advance)
        if (sleeping) { image.finishTransition(); preloader.clear(); setPhotoLoading(false); handler.removeCallbacks(holdStar); frontButtons.cancel(); generation++; FramePower.sleep(this) } else if (active && (!playbackPaused || !displayed)) showNext()
    }

    private fun cached(p: FramePhoto): File {
        val d = resources.displayMetrics
        return File(File(filesDir, "photo-cache").apply { mkdirs() }, FrameCache.name(p.id, FrameCache.suffix(d.widthPixels, d.heightPixels)))
    }
    private fun ensureCached(p:FramePhoto,current:()->Boolean = { true }) {
        val file=cached(p)
        if(synchronized(cacheLock) { file.exists() } || !current()) return
        // A photo that failed to download is not retried until its backoff has passed, so a network that is
        // down does not get hammered once per slide.
        val now=System.currentTimeMillis()
        if(now < (fetchRetryAt[p.id] ?: 0L)) return
        val d=resources.displayMetrics
        val reader=client
        try {
            val bytes=reader.request(p.url + FrameCache.suffix(d.widthPixels, d.heightPixels),image=true)
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Image could not be decoded." }
            if (p.sized && bounds.outWidth != bounds.outHeight && p.width != p.height) {
                sizeChecked.incrementAndGet()
                if ((p.width > p.height) != (bounds.outWidth > bounds.outHeight)) sizeDisagreed.incrementAndGet()
            }
            if(!current()) return
            synchronized(cacheLock) { if(current() && !file.exists()) PrivatePhotosClient.writeAtomic(file,bytes) }
            duplicates.know(p.id, PictureDuplicates.md5(bytes))
            cachedIds.add(p.id)
            prefs.edit().putStringSet("cachedIds",cachedIds.toSet()).apply()
            fetchAttempts.remove(p.id); fetchRetryAt.remove(p.id)
            runCatching { ensureScored(p) }
        } catch (e: Exception) {
            val attempt=(fetchAttempts[p.id] ?: 0)+1
            fetchAttempts[p.id]=attempt
            fetchRetryAt[p.id]=System.currentTimeMillis()+Backoff.delayMs(attempt)
            events.emit("error", "photo_fetch", mapOf("id" to p.id, "attempt" to attempt, "what" to FrameDiagnostics.errorSummary(safeMessage(e)), "message" to safeMessage(e), "class" to e.javaClass.simpleName))
            throw e
        }
    }
    /** The photo's md5, read from its cached file the first time if it was fetched before md5s were kept. */
    private fun ensureMd5(p: FramePhoto): String? {
        duplicates.md5Of(p.id)?.let { return it }
        ensureCached(p)
        val bytes = synchronized(cacheLock) { runCatching { cached(p).readBytes() }.getOrNull() } ?: return null
        return PictureDuplicates.md5(bytes).also { duplicates.know(p.id, it) }
    }
    /** What the controls page shows as the current picture: the cached photo, or the preview made for a collage or pair. */
    private fun currentImage(): ByteArray? {
        val slide = lastSlide ?: return null
        if (slide.photos.size != 1) return multiPreview
        return synchronized(cacheLock) { runCatching { cached(slide.photos[0]).readBytes() }.getOrNull() }
    }
    private fun fullJpeg(b: android.graphics.Bitmap): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
        return out.toByteArray()
    }
    /** One line per saved collage for the controls page: id, date saved, number of photos, newest first. */
    private fun savedCollagesLines(): String = savedCollages.list().joinToString("\n") { c ->
        "${c.id}\t${java.time.Instant.ofEpochMilli(c.savedMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate().format(FrameCaption.DATE)}\t${c.photoIds.size}"
    }
    private fun previewJpeg(b: android.graphics.Bitmap): ByteArray {
        val scale = minOf(1f, 960f / maxOf(b.width, b.height))
        val small = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true) else b
        val out = java.io.ByteArrayOutputStream()
        small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
        if (small !== b) small.recycle()
        return out.toByteArray()
    }
    private fun photoSize(p:FramePhoto):CollageLayout.Size = synchronized(cacheLock) {
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(cached(p).path,bounds)
        CollageLayout.Size(bounds.outWidth,bounds.outHeight)
    }
    private fun qualityFile() = File(filesDir, "photo-quality.json")
    private fun loadHashes() {
        runCatching {
            if (hashFile.exists()) hashFile.forEachLine { line ->
                val at = line.indexOf('\t')
                if (at > 0) line.substring(at + 1).toULongOrNull(16)?.let { hashes[line.substring(0, at)] = it.toLong() }
            }
        }
    }
    private fun loadQualityScores() {
        runCatching {
            val json = JSONObject(qualityFile().readText())
            val rows = json.optJSONObject("scores") ?: JSONObject()
            for (id in rows.keys()) qualityScores[id] = rows.getDouble(id).toFloat()
            json.optJSONObject("details")?.let { d -> for (id in d.keys()) d.optJSONArray(id)?.let { a -> qualityDetails[id] = FloatArray(a.length()) { a.getDouble(it).toFloat() } } }
            qualityMedianCache = if (json.has("median")) json.getDouble("median").toFloat() else null
            qualityMedianKnown = qualityMedianCache != null
        }
    }
    private fun flushQuality() {
        if (!qualityDirty && !duplicates.dirty) return
        qualityDirty = false; qualityPending = 0
        runCatching {
            val rows = JSONObject(); qualityScores.forEach { (id, score) -> rows.put(id, score.toDouble()) }
            val median = qualityMedian()
            val json = JSONObject().put("scores", rows)
            val details = JSONObject(); qualityDetails.forEach { (id, v) -> details.put(id, org.json.JSONArray().apply { v.forEach { put(Math.round(it * 1000.0) / 1000.0) } }) }
            json.put("details", details)
            if (median != null) json.put("median", median.toDouble())
            PrivatePhotosClient.writeAtomic(qualityFile(), json.toString().toByteArray(Charsets.UTF_8))
            val text = StringBuilder(hashes.size * 48)
            hashes.forEach { (id, hash) -> text.append(id).append('\t').append(java.lang.Long.toHexString(hash)).append('\n') }
            PrivatePhotosClient.writeAtomic(hashFile, text.toString().toByteArray(Charsets.UTF_8))
            PrivatePhotosClient.writeAtomic(md5File, duplicates.export().toByteArray(Charsets.UTF_8))
        }
    }
    private fun qualityMedian(): Float? {
        if (!qualityMedianKnown) { qualityMedianCache = PhotoQuality.median(qualityScores.values); qualityMedianKnown = true }
        return qualityMedianCache
    }
    /** Scores a cached photo once, from an analysis copy no larger than [PhotoQuality.ANALYSIS_EDGE]. */
    private val scoreTimes = LongArray(6)   // decode, scale and pixels, luma, measure, hash, photos in the batch; nanoseconds, summed
    private fun ensureScored(p: FramePhoto) {
        // A photo scored by an earlier build still needs its hash, so both have to be present to skip.
        if (qualityScores.containsKey(p.id) && hashes.containsKey(p.id) && (qualityDetails[p.id]?.size ?: 0) >= PhotoQuality.DETAIL_COUNT) return
        val file = cached(p); if (!file.exists()) return
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PhotoQuality.ANALYSIS_EDGE) sample *= 2
        var t0 = System.nanoTime()
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
        scoreTimes[0] += System.nanoTime() - t0; t0 = System.nanoTime()
        var small: android.graphics.Bitmap? = null
        try {
            val scale = PhotoQuality.ANALYSIS_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height)
            val w = maxOf(8, (bitmap.width * scale).toInt()); val h = maxOf(8, (bitmap.height * scale).toInt())
            val copy = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(bitmap, w, h, true).also { small = it } else bitmap
            val pixels = IntArray(copy.width * copy.height)
            copy.getPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
            scoreTimes[1] += System.nanoTime() - t0; t0 = System.nanoTime()
            val luma = IntArray(pixels.size)
            for (i in pixels.indices) {
                val c = pixels[i]
                luma[i] = ((77 * ((c shr 16) and 255) + 150 * ((c shr 8) and 255) + 29 * (c and 255)) shr 8)
            }
            scoreTimes[2] += System.nanoTime() - t0; t0 = System.nanoTime()
            val score = PhotoQuality.measure(luma, copy.width, copy.height, pixels)
            scoreTimes[3] += System.nanoTime() - t0; t0 = System.nanoTime()
            qualityScores[p.id] = PhotoQuality.stored(score); qualityDetails[p.id] = score.details()
            // Same pixels, one extra pass: a hash that lets near-identical frames be recognised later.
            hashes[p.id] = PhotoSimilarity.dhash(luma, copy.width, copy.height)
            scoreTimes[4] += System.nanoTime() - t0; scoreTimes[5]++
            if (scoreTimes[5] >= 50L) synchronized(scoreTimes) { if (scoreTimes[5] >= 50L) {
                val n = scoreTimes[5].toDouble(); fun ms(i: Int) = Math.round(scoreTimes[i] / n / 10_000.0) / 100.0
                events.emit("score", "batch", mapOf("photos" to scoreTimes[5], "decodeMs" to ms(0), "scaleMs" to ms(1), "lumaMs" to ms(2), "measureMs" to ms(3), "hashMs" to ms(4), "copyPixels" to copy.width * copy.height))
                scoreTimes.fill(0L) } }
            qualityMedianKnown = false; qualityDirty = true
            if (++qualityPending >= 25) flushQuality()
        } finally {
            if (small != null && small !== bitmap) small.recycle()
            bitmap.recycle()
        }
    }
    /** Cached, and not excluded by the quality gate, for collage use. */
    private fun sharpness() = Sharpness.of(prefs.getString("skipBlurry",null))
    /**
     * The sharpness test as the settings and scores stand now. The setting and the album median are read once, here,
     * not per photo: building a round applies this to every photo in the album on the UI thread, and a preference
     * lookup per photo made that take hundreds of milliseconds on the frame.
     */
    private fun sharpnessGate(): (FramePhoto) -> Boolean {
        val fraction = sharpness().fraction
        val median = qualityMedian()
        val starred = favorites.ids
        // A photo the owner starred is shown whatever its measured sharpness.
        return { p -> p.id in starred || PhotoQuality.acceptable(qualityScores[p.id], median, fraction) }
    }
    private fun softCount(): Int {
        val fraction = sharpness().fraction
        val median = qualityMedian()
        return qualityScores.count { !PhotoQuality.acceptable(it.value, median, fraction) }
    }
    /** Dimensions of a photo that is already cached; an uncached photo has no known orientation yet. */
    private fun cachedSize(p:FramePhoto):CollageLayout.Size? = runCatching {
        if (!cached(p).exists()) null else photoSize(p)
    }.getOrNull()
    private fun frameOrientation(): FrameOrientation {
        val d = resources.displayMetrics
        return PairSelection.orientation(d.widthPixels, d.heightPixels)
    }
    private fun bitmap(p:FramePhoto,maxEdge:Int=2400):android.graphics.Bitmap {
        // Downloading on the UI thread is what freezes the whole frame when a fetch is slow, and a frozen UI
        // thread also stops installs, previews and pause from ever running. Render a placeholder instead and
        // let the preloader fetch it; the slide is repainted when the file arrives.
        if(android.os.Looper.myLooper() == android.os.Looper.getMainLooper() && p.id !in cachedIds) {
            placeholderPhotos[p.id]=p; preloader.plan(listOf(p))
            return placeholder
        }
        ensureCached(p)
        return synchronized(cacheLock) {
            val file=cached(p); file.setLastModified(System.currentTimeMillis())
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(file.path,bounds)
            val options=BitmapFactory.Options().apply { inSampleSize=1 }
            while(bounds.outWidth/options.inSampleSize > maxEdge || bounds.outHeight/options.inSampleSize > maxEdge) options.inSampleSize *= 2
            val decoded = BitmapFactory.decodeFile(file.path,options) ?: run { file.delete(); error("Cached image could not be decoded.") }
            decoded
        }.also { if (!qualityScores.containsKey(p.id)) runCatching { ensureScored(p) } }
    }
    /** Scores a couple of cached photos that an earlier build scored without the newer numbers, after each slide, so the display path never waits for it. */
    private fun backfillScores() {
        scorer.execute {
            var done = 0
            for (p in photos) {
                if (done >= 2 || closed || !active) break
                if (p.id in cachedIds && (qualityDetails[p.id]?.size ?: 0) < PhotoQuality.DETAIL_COUNT) { runCatching { ensureScored(p) }; done++ }
            }
        }
    }
    private fun planPreloads() {
        if(closed || !active || sleeping || !prefs.getBoolean("preload",true)) { preloader.clear(); return }
        if(playlist.isNotEmpty() && index >= playlist.size) rebuild()
        // A pair needs two ready photos of the opposite orientation, so keep one more queued.
        preloader.plan(chooser.preloadPlan(slideContext(), if(prefs.getBoolean("pairs",true)) 4 else 3))
    }
    private fun slideContext(): SlideContext {
        val d=resources.displayMetrics
        val gate=sharpnessGate()
        return SlideContext(photos,cachedIds,{ cached(it).exists() },::cachedSize,{ p -> p.id in cachedIds && gate(p) },hashes,d.widthPixels,d.heightPixels,
            prefs.getBoolean("collages",true),prefs.getInt("collageEvery",20),enabledThemes(),
            prefs.getBoolean("pairs",true),playHistory,gate,fill = prefs.getBoolean("crop",true),
            today = LocalDate.now(),memoryDays = prefs.getInt("memoryDays",14),dayIndexOverride = dayIndex(),recentPercent = prefs.getInt("recentPercent",50),recency = Recency.of(prefs.getString("recencyBias",null)),
            saved = savedCollages.list(), favoritePercent = favoriteShare().percent)
    }
    /** What the log records about one photo: where it is in time and what its scores were, all from memory. */
    private fun photoTrail(p: FramePhoto): Map<String, Any?> {
        val v = qualityDetails[p.id]
        return mapOf("id" to p.id, "day" to p.takenMs / 86_400_000L, "favorite" to (p.id in favorites.ids), "sharpness" to qualityScores[p.id],
            "mean" to v?.getOrNull(0), "contrast" to v?.getOrNull(1), "p10" to v?.getOrNull(2), "p95" to v?.getOrNull(3), "shadow" to v?.getOrNull(4), "highlight" to v?.getOrNull(5), "clipped" to v?.getOrNull(6),
            "top3" to v?.getOrNull(7), "centerSharpness" to v?.getOrNull(8), "colorfulness" to v?.getOrNull(9), "colors" to v?.getOrNull(10))
    }
    private fun markDisplayed(slide:FrameSlide,fromHistory:Boolean=false) {
        lastSlide=slide; history.record(slide,fromHistory)
        if(slide.collage && !fromHistory) { val ids=slide.photos.map { it.id }; val shownJpeg=collageJpeg; historyWriter.execute { runCatching { savedCollages.markShown(ids, System.currentTimeMillis(), shownJpeg) } } }
        updateFavoriteBadge()
        if(!fromHistory) {
            collageCadence.displayed(slide.collage)
            // Record what was on the panel so the deck can prefer what has not been seen.
            chooser.claim(slide.photos.map { it.id }, playHistory, System.currentTimeMillis())
            val starred = slide.photos.count { favorites.isFavorite(it.id) }
            if (starred > 0) {
                favoriteLog.record(LocalDate.now().toEpochDay(), starred)
                val text = favoriteLog.export()
                historyWriter.execute { runCatching { Favorites.write(favoriteLogFile, text) } }
            }
            if(pendingPlays.addAndGet(slide.photos.size) >= 20) flushHistory()
        }
        // A single photo uses the caption; multi-photo slides label every picture inside the renderer instead,
        // so no text ever lands in the paddings. Undated album entries get no label rather than January 1970.
        val first=slide.photos.first()
        refreshCaption(slide)
        if(priorityIds.removeAll(slide.photos.map { it.id }.toSet())) prefs.edit().putStringSet("priorityIds",priorityIds.toSet()).apply()
    }
    private fun trimCache() = synchronized(cacheLock) {
        val files = File(filesDir, "photo-cache").listFiles()?.filter { it.extension == "jpg" }?.sortedBy { it.lastModified() } ?: return@synchronized
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= 512L * 1024 * 1024) break
            val length = file.length(); if (file.delete()) total -= length
        }
    }
    private fun showNext() {
        if (!active || closed || sleeping) return
        handler.removeCallbacks(advance)
        history.next()?.let { showSlide(it, fromHistory = true); return }
        if (day != LocalDate.now() || index >= playlist.size) rebuild()
        if (playlist.isEmpty()) { showControls(); return }
        // A queue that held only soft photos runs dry here; build a fresh cycle once rather than show nothing.
        val slide = chooser.next(slideContext(),lastSlide) ?: run { rebuild(); chooser.next(slideContext(),lastSlide) }
        // Nothing can be shown right now (every photo left would not fill the frame): keep the current picture and look again.
        if (slide == null) scheduleAdvance(30_000) else showSlide(slide)
    }
    private fun showPrevious() {
        if (!active || closed || sleeping) return
        // Nothing earlier to show (right after a start, or at the first photo of the history): say so, as the frame's
        // original app does, instead of doing nothing.
        val previous = history.previous() ?: run { waveSlide = 0; android.widget.Toast.makeText(this, "This is the first photo.", android.widget.Toast.LENGTH_SHORT).show(); return }
        handler.removeCallbacks(advance)
        showSlide(previous, fromHistory = true)
    }
    private fun setPhotoLoading(loading: Boolean) {
        photoLoading = loading
    }
    private fun showSlide(slide: FrameSlide, fromHistory: Boolean = false) {
        val cause = slideCause; slideCause = "timer"
        val ticket = ++generation
        setPhotoLoading(true)
        images.execute {
            if (ticket != generation || closed || !active || sleeping) return@execute
            try {
                // The same picture can sit in both albums under two ids; skip it if its twin was on the panel lately.
                // Collages and pairs are not checked, and a run of skips ends so the frame never goes blank.
                if (!fromHistory && !slide.collage && !slide.pair && duplicateRun < 5) {
                    val photo = slide.photos.first()
                    if (ensureMd5(photo) != null && duplicates.recentTwin(photo.id, { playHistory[it]?.lastShownMs }, System.currentTimeMillis()) != null) {
                        duplicateRun++; duplicatesSkipped++
                        events.emit("slide", "skipped", mapOf("reason" to "duplicate_twin", "id" to photo.id, "run" to duplicateRun))
                        handler.post { if (!closed && active && ticket == generation) { setPhotoLoading(false); slideCause = cause; showNext() } }
                        return@execute
                    }
                }
                val b = if(slide.collage || slide.pair) {
                    val d=resources.displayMetrics
                    // Multi-photo slides cover the frame with the least cropping the photos allow.
                    FrameCollage.render(slide.photos,d.widthPixels,d.heightPixels,prefs.getBoolean("blurBackground",true),
                        prefs.getBoolean("date",true) && prefs.getString("dateStyle",DATE_ON_PICTURE) == DATE_ON_PICTURE,
                        ::photoSize,{ p,edge -> bitmap(p,edge) },fill=true,strict=prefs.getBoolean("crop",true) && prefs.getBoolean("pairs",true))
                } else bitmap(slide.photos.first())
                if (ticket != generation || closed || !active || sleeping) { b.recycle(); return@execute }
                // A photo whose size the album did not give is judged here, from the picture itself, because the chooser could not tell:
                // when it does not fill the frame and bars are not allowed it is passed over, and the chooser pairs it next time now that
                // its size is known. A photo with a size was judged once, when it was chosen; it is not judged again from the decoded picture.
                if (!fromHistory && !slide.collage && !slide.pair && !slide.photos.first().sized && prefs.getBoolean("crop",true) && prefs.getBoolean("pairs",true) && misfitRun < 8) {
                    val d = resources.displayMetrics
                    if (!FrameFill.fills(b.width, b.height, d.widthPixels, d.heightPixels)) {
                        b.recycle(); misfitRun++
                        events.emit("slide", "skipped", mapOf("reason" to "misfit", "id" to slide.photos.first().id, "run" to misfitRun, "w" to b.width, "h" to b.height,
                            "crop" to FrameFill.crop(b.width, b.height, d.widthPixels, d.heightPixels), "limit" to FrameFill.MAX_CROP + FrameFill.ROUNDING))
                        handler.post { if (!closed && active && ticket == generation) { setPhotoLoading(false); slideCause = cause; showNext() } }
                        return@execute
                    }
                }
                trimCache()
                val preview = if (slide.collage || slide.pair) runCatching { previewJpeg(b) }.getOrNull() else null
                val full = if (slide.collage) runCatching { fullJpeg(b) }.getOrNull() else null
                val tiles = if (slide.collage || slide.pair) runCatching {
                    val d = resources.displayMetrics
                    CollageLayout.place(d.widthPixels, d.heightPixels, slide.photos.map(::photoSize), fill = true).panels to
                        d.widthPixels / CollageLayout.outputSize(d.widthPixels, d.heightPixels).first.toFloat()
                }.getOrNull() else null
                val rects = if (tiles == null) emptyList() else {
                    val (ow, oh) = CollageLayout.outputSize(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
                    PhotoLinks.tiles(tiles.first, slide.photos, ow, oh)
                }
                val background = FramePhotoView.background(b)
                handler.post {
                    if (closed || !active || sleeping || ticket != generation) {
                        b.recycle(); background.recycle(); return@post
                    }
                    setPhotoLoading(false)
                    // A wave's direction applies to the photo it brings, not to a later one (and not if nothing was shown for it).
                    val slideNow = if (android.os.SystemClock.uptimeMillis() - waveSlideAt < 8_000) waveSlide else 0
                    waveSlide = 0
                    image.setPhoto(b, background, slideNow)
                    multiPreview = preview; collageJpeg = full; shownAt = System.currentTimeMillis()
                    tilePanels = tiles?.first ?: emptyList(); tileScale = tiles?.second ?: 1f; tileRects = rects
                    markDisplayed(slide,fromHistory)
                    events.emit("slide", "shown", mapOf("mode" to slide.mode.name, "cause" to cause, "fromHistory" to fromHistory, "photos" to slide.photos.map(::photoTrail)))
                    duplicateRun = 0; misfitRun = 0
                    backfillScores()
                    displayed = true; failures = 0
                    planPreloads()
                    if (android.os.SystemClock.uptimeMillis() >= controlsUntil) controls.visibility = View.GONE
                    scheduleAdvance(prefs.getInt("seconds", 30) * 1000L)
                }
            } catch (e: Exception) {
                handler.post {
                    if (closed || !active || ticket != generation) return@post
                    setPhotoLoading(false)
                    history.forget(slide)
                    failures++; status.text = "$title\n${safeMessage(e)}\nTrying another photo."
                    events.emit("error", "photo_show", mapOf("ids" to slide.photos.map { it.id }, "what" to FrameDiagnostics.errorSummary(safeMessage(e)), "message" to safeMessage(e), "class" to e.javaClass.simpleName))
                    if (!displayed) showControls()
                    if (e.message?.contains("HTTP 403") == true && System.currentTimeMillis() - lastPhotoRecovery > 300_000) {
                        lastPhotoRecovery = System.currentTimeMillis()
                        startPass(0, evenIfAsleep = true)
                    }
                    val offline = (playlist.indices.filter { it >= index } + playlist.indices.filter { it < index }).firstOrNull { cached(playlist[it]).exists() }
                    if (offline != null) index = offline
                    scheduleAdvance(if (failures > 2 && offline == null) 30_000 else 1000)
                }
            }
        }
    }
    /**
     * Reads one album in full and saves it; [done] runs when the read is over, however it ended. [id] is the album's id, or null for an album not yet in the
     * list, which joins it when the read succeeds: nothing is added by a read that fails. The slideshow keeps playing from the last complete list meanwhile.
     */
    private fun readAlbum(id: String?, link: String, done: () -> Unit = {}) {
        if (link.isBlank() || !syncing.compareAndSet(false, true)) { done(); return }
        prefs.edit().putLong("lastSyncAttempt", System.currentTimeMillis()).apply()
        val label = albums.firstOrNull { it.id == id }?.title ?: "the new album"
        albumSwitching = id == null
        setupMessage = "Loading $label. The existing slideshow continues until it is ready."
        status.text = "$label · checking Google Photos…"
        network.execute {
            try {
                val previous = albums.firstOrNull { it.id == id }
                val existing = photos.associateBy { it.id }
                val discovered = System.currentTimeMillis()
                val reader = PrivatePhotosClient(this, anonymous = true)
                val progress: (Int) -> Unit = { count ->
                    if (albumSwitching) setupMessage = "Reading $label: $count photos…"
                    handler.post { if (!closed) status.text = "$label · reading $count photos…" }
                }
                val shared = reader.syncShared(link, progress)
                val fresh = shared.photos
                // The weight is read as late as it can be: it may have been changed on the page while the album was being read.
                val updated = SavedAlbum(previous?.id ?: AlbumReads.newId(albums.map { it.id }.toSet()), link, shared.title, fresh, shared.share, shared.itemCount ?: fresh.size,
                    System.currentTimeMillis(), albums.firstOrNull { it.id == previous?.id }?.weight ?: 1.0, previous?.sourceId ?: "shared")
                fun withUpdated(list: List<SavedAlbum>) = if (list.any { it.id == updated.id }) list.map { if (it.id == updated.id) updated else it } else list + updated
                // Sorted once here, on the sync thread: the deck cannot afford to sort 15,000 photos per rebuild.
                val combined = combine(withUpdated(albums))
                // The first read of an album gives no photo a first showing: a whole album would otherwise take the screen for hours.
                val byRecency = combined.byRecency
                    .map { p -> p.copy(discoveredMs = if (previous == null) 0 else existing[p.id]?.discoveredMs ?: discovered) }
                saveAlbum(updated)
                // The size also stays in the preferences for the album the build before this one knew, which reads it there.
                prefs.edit().putLong("lastSuccessfulSync", System.currentTimeMillis()).apply { if (updated.id == AlbumStore.LEGACY) putInt("fullAlbumCount", updated.itemCount) }
                    .remove("nextSyncAttemptAt").apply()
                events.emit("sync", "ok", mapOf("photos" to fresh.size, "album" to if (updated.id == AlbumStore.LEGACY) "main" else updated.id))
                syncAttempts = 0
                handler.removeCallbacks(syncRetry)
                updateAlbums(::withUpdated)
                if (previous == null) saveAlbumOrder()
                cleanPhotoCache(combined.photos)
                handler.post {
                    if (!closed) {
                        // Refresh history URLs and remove deleted items while retaining navigation within the albums.
                        val refreshed = combined.photos.associateBy { it.id }
                        history.transform { old -> old.photos.mapNotNull { refreshed[it.id] }.takeIf { it.size == old.photos.size }?.let { FrameSlide(it, old.mode) } }
                        if (previous != null) priorityIds.addAll(combined.photos.filter { it.id !in existing }.map { it.id })
                        priorityIds.retainAll(combined.photos.map { it.id }.toSet())
                        prefs.edit().putStringSet("priorityIds", priorityIds.toSet()).apply()
                        val hasAdditions = priorityIds.isNotEmpty()
                        flushQuality()
                        chooser.forgetCollagePlan()
                        client = reader
                        photos = combined.photos; photosByRecency = byRecency; rebuild(); planPreloads()
                        setupMessage = "Connected through shared link (no account cookies). Displaying ${combined.photos.size} photos from ${albums.size} album${if (albums.size == 1) "" else "s"}."
                        status.text = "${albums.joinToString(" + ") { it.title }} · ${combined.photos.size} photos\nUpdated ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())} · checks every two minutes"
                        if ((!displayed || previous == null || hasAdditions) && active && (!playbackPaused || !displayed || previous == null)) { slideCause = "album change"; showNext() }
                    }
                }
            } catch (e: Exception) {
                // Space attempts out and scatter them: two frames failing together must not retry in lockstep,
                // and an outage should not mean one request per hour with no progress in between.
                if(Backoff.retryable(e)) {
                    syncAttempts += 1
                    val wait = Backoff.delayMs(syncAttempts)
                    prefs.edit().putLong("nextSyncAttemptAt", System.currentTimeMillis() + wait).apply()
                    handler.removeCallbacks(syncRetry)
                    handler.postDelayed(syncRetry, wait)
                }
                events.emit("sync", "error", mapOf("what" to FrameDiagnostics.errorSummary(safeMessage(e)), "message" to safeMessage(e), "class" to e.javaClass.simpleName, "album" to (id ?: "new")))
                setupMessage = "Could not update $label: ${safeMessage(e)}. The albums already connected keep playing."
                handler.post { if (!closed) status.text = "$label\n${safeMessage(e)}\nKeeping the last complete photo index." }
            } finally {
                syncing.set(false)
                handler.post { albumSwitching = false }
                done()
            }
        }
    }

    /** Deletes cached pictures that no photo of [pool] is: after a read, and when an album leaves. Runs on a worker thread. */
    private fun cleanPhotoCache(pool: List<FramePhoto>) {
        val valid = pool.map { cached(it).name }.toHashSet()
        File(filesDir, "photo-cache").listFiles()?.filter { it.extension == "jpg" && it.name !in valid }?.forEach { it.delete() }
    }

    /**
     * Connects another shared album. The link is opened with the cheap size request first, so one that does not open adds nothing and says why; a link that
     * opens is read in full and joins the albums when that succeeds, and a pass then checks the others.
     */
    private fun addAlbum(link: String) {
        network.execute {
            try { PrivatePhotosClient(this, anonymous = true).sharedCount(link) } catch (e: Exception) {
                setupMessage = "That link did not open (${safeMessage(e)}). Nothing was added."
                events.emit("sync", "add_refused", mapOf("what" to FrameDiagnostics.errorSummary(safeMessage(e))))
                return@execute
            }
            handler.post { if (!closed && albums.none { it.link == link }) readAlbum(null, link) { handler.post { startPass(null, evenIfAsleep = true) } } }
        }
    }

    /** How much more often each photo of an album is drawn than one of an album at weight 1 (see [AlbumWeights]). The next plan uses it; the one in progress plays out. */
    private fun setAlbumWeight(id: String, weight: Double) {
        val target = albums.firstOrNull { it.id == id } ?: return
        if (target.weight == weight) return
        val updated = target.copy(weight = weight)
        updateAlbums { list -> list.map { if (it.id == id) updated else it } }
        events.emit("sync", "album_weight", mapOf("album" to id, "weight" to weight))
        rebuild(); planPreloads()
        network.execute { runCatching { saveAlbum(updated) } }
    }

    /**
     * Takes an album off: its photos leave the slideshow at once, its file and cached pictures are deleted, and the play history of its photos is kept for
     * [RemovedHistory.KEEP_MS] so that adding the album back does not make the frame forget what it showed.
     */
    private fun removeAlbum(id: String) {
        val target = albums.firstOrNull { it.id == id } ?: return
        updateAlbums { list -> list.filter { it.id != id } }
        File(filesDir, AlbumStore.fileName(id)).delete()
        saveAlbumOrder()
        val now = System.currentTimeMillis()
        removedHistory = removedHistory.with(target.photos.map { it.id }.filter { playHistory.containsKey(it) }, now)
        runCatching { PrivatePhotosClient.writeAtomic(removedHistoryFile, removedHistory.text().toByteArray(Charsets.UTF_8)) }
        events.emit("sync", "album_removed", mapOf("album" to id, "photos" to target.photos.size, "historyKept" to removedHistory.size))
        network.execute {
            val remaining = albums
            val combined = combine(remaining)
            cleanPhotoCache(combined.photos)
            handler.post {
                if (closed) return@post
                val refreshed = combined.photos.associateBy { it.id }
                history.transform { old -> old.photos.mapNotNull { refreshed[it.id] }.takeIf { it.size == old.photos.size }?.let { FrameSlide(it, old.mode) } }
                priorityIds.retainAll(refreshed.keys); prefs.edit().putStringSet("priorityIds", priorityIds.toSet()).apply()
                chooser.forgetCollagePlan()
                photos = combined.photos; photosByRecency = combined.byRecency; rebuild(); planPreloads()
                setupMessage = if (remaining.isEmpty()) "No album is connected. Add a shared album link on the Albums tab." else "Removed ${target.title}. Displaying ${combined.photos.size} photos from ${remaining.size} album${if (remaining.size == 1) "" else "s"}."
                status.text = if (remaining.isEmpty()) "No album connected" else "${remaining.joinToString(" + ") { it.title }} · ${combined.photos.size} photos"
                if (active && !playbackPaused && combined.photos.isNotEmpty()) { slideCause = "album change"; showNext() }
            }
        }
    }
    private fun safeMessage(e: Exception): String = when (e) {
        is IllegalStateException, is IllegalArgumentException -> e.message?.take(180) ?: "Photo access needs attention."
        is java.net.SocketTimeoutException -> "Google did not respond in time."
        is java.io.IOException -> "Network unavailable or Google could not be reached."
        else -> "Photo access needs attention (${e.javaClass.simpleName})."
    }
    override fun onNewIntent(newIntent: android.content.Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        if (newIntent.action == FramePower.WAKE || newIntent.action == FramePower.SLEEP) {
            FramePower.record(this, "Scheduled activity: ${newIntent.action}")
            FramePower.schedule(this)
            checkSchedule(force = true)
        }
    }
    private fun enterFullscreen() {
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.statusBarColor=Color.BLACK; window.navigationBarColor=Color.BLACK
        window.decorView.systemUiVisibility=(View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus && !closed) enterFullscreen()
    }
    /**
     * Identifies the installed build. The version name does not change between builds, so a stale or wrong install is
     * otherwise invisible. The SHA-256 is of the installed APK file, so it matches `shasum -a 256 app-debug.apk` on
     * the Mac; it is computed once on a background thread because the file is about 16 MB.
     */
    @Volatile private var apkSha: String? = null
    private fun buildReport(): String {
        if (apkSha == null) {
            apkSha = "computing"
            Thread {
                apkSha = runCatching {
                    val md = java.security.MessageDigest.getInstance("SHA-256")
                    java.io.File(applicationInfo.sourceDir).inputStream().use { input ->
                        val buf = ByteArray(65536)
                        while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                    }
                    md.digest().joinToString("") { "%02x".format(it) }
                }.getOrElse { "unavailable" }
            }.start()
        }
        val updated = runCatching { packageManager.getPackageInfo(packageName, 0).lastUpdateTime }.getOrDefault(0L)
        val size = runCatching { java.io.File(applicationInfo.sourceDir).length() }.getOrDefault(0L)
        val when_ = if (updated > 0) java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(updated)) else "unknown"
        return "Installed build: APK SHA-256 $apkSha; $size bytes; installed $when_"
    }
    /**
     * Screen brightness is set from the ambient light level (see AmbientBrightness). The owner's daytime percentage is the
     * ceiling; the "ambient" setting turns the following off. The sensor is only read while the activity is resumed.
     */
    private val lightSmoother = AmbientBrightness.Estimator()
    /** The device's own lux to backlight table (Android's automatic brightness calibration), else none (fixed brightness). */
    private val brightnessCurve: AmbientBrightness.Curve? by lazy {
        val res = android.content.res.Resources.getSystem()
        fun array(name: String): IntArray? = res.getIdentifier(name, "array", "android").takeIf { it != 0 }
            ?.let { try { res.getIntArray(it) } catch (_: Exception) { null } }
        val levels = array("config_autoBrightnessLevels")
        val values = array("config_autoBrightnessLcdBacklightValues")
        if (levels != null && values != null) AmbientBrightness.Curve.fromDevice(levels, values) else null
    }
    private var shownBrightness: Float? = null
    private var rawLux: Float? = null
    private val lightListener = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            rawLux = e.values[0]
            lightSmoother.add(e.values[0], android.os.SystemClock.elapsedRealtime())
            applyBrightness()
        }
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) = Unit
    }
    /** True until the sensor has given its first reading, when the ambient light setting is on and there is a table to use. */
    private fun waitingForLight() = prefs.getBoolean("ambient", true) && brightnessCurve != null && lightSmoother.lux == null
    /** The level to set when the activity starts or wakes: the dimmest, until the first reading, so a dark room never gets a bright start. */
    private fun startBrightness(): Float = if (waitingForLight()) 0f else currentBrightness()
    /** If no reading ever arrives (no working sensor), use the daytime level rather than stay dim. */
    private val lightTimeout = Runnable { if (lightSmoother.lux == null && !sleeping) applyBrightness(force = true) }
    private fun currentBrightness(): Float =
        AmbientBrightness.level(prefs.getInt("brightness", 55), lightSmoother.lux, prefs.getBoolean("ambient", true), brightnessCurve)
    private var brightnessTarget: Float? = null
    private var brightnessTickAt = 0L
    private fun setWindowBrightness(level: Float) {
        window.attributes = window.attributes.apply { screenBrightness = level }
        shownBrightness = level
    }
    /** Glides the screen toward the target every 40 ms until it arrives, so a change is quick but never a jump. */
    private val brightnessTick = object : Runnable {
        override fun run() {
            val target = brightnessTarget ?: return
            if (sleeping) return
            val now = android.os.SystemClock.elapsedRealtime()
            val next = AmbientBrightness.glide(shownBrightness ?: target, target, now - brightnessTickAt)
            brightnessTickAt = now
            setWindowBrightness(next)
            if (next != target) handler.postDelayed(this, 40)
        }
    }
    private fun applyBrightness(force: Boolean = false) {
        if (sleeping) return
        val target = AmbientBrightness.settle(if (force) null else brightnessTarget, currentBrightness())
        brightnessTarget = target
        if (force || shownBrightness == null) { handler.removeCallbacks(brightnessTick); setWindowBrightness(target); return }
        if (!handler.hasCallbacks(brightnessTick) && shownBrightness != target) {
            brightnessTickAt = android.os.SystemClock.elapsedRealtime()
            handler.post(brightnessTick)
        }
    }
    /** Re-evaluates the light estimate every 250 ms, as Android does, because readings can stop coming when the light is steady. */
    private val lightTick = object : Runnable {
        override fun run() {
            if (lightSmoother.update(android.os.SystemClock.elapsedRealtime())) applyBrightness()
            handler.postDelayed(this, 250)
        }
    }
    private fun startLightSensor() {
        val sm = getSystemService(android.hardware.SensorManager::class.java)
        sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT)?.let { sm.registerListener(lightListener, it, android.hardware.SensorManager.SENSOR_DELAY_NORMAL) }
        handler.removeCallbacks(lightTick); handler.postDelayed(lightTick, 250)
    }
    private fun stopLightSensor() { handler.removeCallbacks(brightnessTick); handler.removeCallbacks(lightTick); getSystemService(android.hardware.SensorManager::class.java).unregisterListener(lightListener) }
    private fun lightReport(): String =
        AmbientBrightness.report(prefs.getBoolean("ambient", true), brightnessCurve, rawLux, lightSmoother.lux, shownBrightness, prefs.getInt("brightness", 55))
    override fun onResume() {
        super.onResume(); active = true; enterFullscreen()
        startLightSensor(); front.start(); buttonFade.start(front.inProximity); proximityHand.start()
        setShowWhenLocked(true); setTurnScreenOn(true)
        if (intent.action == FramePower.WAKE || intent.action == FramePower.SLEEP)
            FramePower.record(this, "Scheduled display resumed")
        FramePower.schedule(this)
        checkSchedule(force = true); if (!playbackPaused || !displayed) { slideCause = "resume"; showNext() }; planPreloads(); startPass(null)
    }
    override fun onPause() { proximityHand.stop(); front.stop(); events.emit("session", "pause"); events.flush(); flushQuality(); image.finishTransition(); preloader.clear(); setPhotoLoading(false); handler.removeCallbacks(holdStar); frontButtons.cancel(); buttonFade.stop(); stopLightSensor(); super.onPause(); active = false; generation++; handler.removeCallbacks(advance) }
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) { if (controls.visibility == View.VISIBLE) showControls() }
        return super.dispatchTouchEvent(event)
    }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val rotation = windowManager.defaultDisplay.rotation
        if (event.device?.name == "as9061d_key" && FrameButtons.supports(event.keyCode)) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN) front.buttonDown()
            else if (event.action == android.view.KeyEvent.ACTION_UP) front.buttonUp()
        }
        if (android.os.Build.MODEL == "Lenovo CD-3L501F" && event.device?.name == "as9061d_key" && FrameButtons.supports(event.keyCode) && active && !closed && !sleeping) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (event.action == android.view.KeyEvent.ACTION_DOWN && controls.visibility == View.VISIBLE) showControls()
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                performFrontAction(frontButtons.down(event.keyCode, now))
                if (event.keyCode == FrameButtons.STAR) { handler.removeCallbacks(holdStar); handler.postDelayed(holdStar, FrameButtons.HOLD_MS) }
            } else if (event.action == android.view.KeyEvent.ACTION_UP) {
                if (event.keyCode == FrameButtons.STAR) handler.removeCallbacks(holdStar)
                val action = frontButtons.up(event.keyCode, now, event.isCanceled)
                if (FrameButtons.closesControls(action, controls.visibility == View.VISIBLE)) hideControls() else performFrontAction(action)
            }
            return true
        }
        if (android.os.Build.MODEL == "Lenovo CD-3L501F" && event.device?.name == "gesture" && event.keyCode in 289..294) {
            if (event.action == android.view.KeyEvent.ACTION_UP) front.gestureKeyUp(event.keyCode, rotation, event.isCanceled)
            // The key is ours to consume while gestures are on and the slideshow is showing; otherwise it takes its usual course.
            if (prefs.getBoolean("gestures", true) && active && !closed && !sleeping && controls.visibility != View.VISIBLE) return true
        }
        return super.dispatchKeyEvent(event)
    }
    /** Changes the picture for a wave, sliding it the way the hand moved so the wave is seen to have been read correctly. */
    private fun performWave(action: Int, keyCode: Int) {
        events.emit("gesture", "wave", mapOf("action" to if (action > 0) "next" else "previous", "keyCode" to keyCode, "rotation" to windowManager.defaultDisplay.rotation))
        // Next is a wave to the left, which moves the picture left; previous is a wave to the right.
        waveSlide = -action.coerceIn(-1, 1); waveSlideAt = android.os.SystemClock.uptimeMillis()
        slideCause = "wave"
        if (action > 0) showNext() else showPrevious()
    }
    private fun updateHoliday() {
        holidayBorder.showTheme(HolidayTheme.resolve(prefs.getString("holidayTheme", "off").orEmpty(), LocalDate.now()))
    }

    /** The "Your album" card, from the catalog, the play history and the settings as they stand when the page is opened. */
    private fun albumCardHtml(): String {
        val settings = AlbumStats.Settings(cycleSettings().roundSize, prefs.getInt("recentPercent",50), prefs.getInt("memoryDays",14),
            prefs.getInt("seconds",30), awakeHours())
        val seasonal = if (seasonalKey == seasonalKeyNow()) seasonalPhotos else null
        return AlbumCard.html(AlbumStats.compute(photos, LocalDate.now(), playHistory, System.currentTimeMillis(), settings, seasonal))
    }

    /** The state for the JSON interface: values and ids, never worded text. The page words them. */
    /** Changes whenever a new APK is installed, so an open controls page can tell that the frame now runs different code. */
    private val buildId: String by lazy {
        FrameWeb.VERSION + "/" + (runCatching { packageManager.getPackageInfo(packageName, 0).lastUpdateTime }.getOrDefault(0L))
    }

    /** The refresh error still standing: the last one, unless a refresh has succeeded since. Read from the event log, which keeps these across restarts. */
    private fun currentSyncError(): String? {
        val error = events.last("sync", "error") ?: return null
        val ok = events.last("sync", "ok")
        return if (ok != null && ok.seq > error.seq) null else error.text("message")?.takeIf { it.isNotBlank() }
    }

    /** The size-check error still standing: the last one, unless a size check or a refresh has succeeded since. */
    private fun currentCountError(): String? {
        val error = events.last("sync", "count_error") ?: return null
        val newest = maxOf(events.last("sync", "count_check")?.seq ?: 0L, events.last("sync", "ok")?.seq ?: 0L)
        return if (newest > error.seq) null else error.text("message")?.takeIf { it.isNotBlank() }
    }

    /** The newer of the last photo download error and the last photo display error. */
    private fun lastPhotoError(): EventLog.Event? = listOfNotNull(events.last("error", "photo_fetch"), events.last("error", "photo_show")).maxByOrNull { it.seq }

    private fun apiSnapshot(): FrameApi.Snapshot {
        fun ms(key: String): Long? = prefs.getLong(key, 0).takeIf { it != 0L }
        fun note(key: String): String? = prefs.getString(key, null)?.takeIf { it.isNotBlank() }
        val preloadEntries = preloader.snapshot()
        val share = favoriteShare()
        val count = favorites.count
        val slots = PlaybackEngine.slotsPerDay(prefs.getInt("seconds", 30), awakeHours())
        val (perDay, returnDays) = FrameApi.favoritePace(count, share.percent, slots)
        val today = LocalDate.now().toEpochDay()
        val deck = PhotoDeck.stats(photos, playHistory)
        val slide = lastSlide
        val zone = java.time.ZoneId.systemDefault()
        val preloadOn = prefs.getBoolean("preload", true)
        return FrameApi.Snapshot(
            version = FrameWeb.VERSION, build = buildId, timeMs = System.currentTimeMillis(), zoneId = zone.id, zoneOffsetSeconds = java.time.ZonedDateTime.now(zone).offset.totalSeconds,
            health = FrameApi.Health(needsSetup = photos.isEmpty(), legacySession = photos.isNotEmpty() && sharedLink.isBlank(), shared = sharedLink.isNotBlank(),
                syncing = syncing.get(), busy = albumSwitching || syncing.get() || preloadEntries.any { it.status == PhotoPreloader.Status.QUEUED || it.status == PhotoPreloader.Status.LOADING },
                setupMessage = setupMessage.takeIf { it.isNotBlank() }),
            album = FrameApi.Album(title = title, sharedLink = sharedLink.takeIf { it.isNotBlank() }, photoCount = photos.size, pending = priorityIds.size, lastSuccessfulSync = ms("lastSuccessfulSync"), lastSyncAttempt = ms("lastSyncAttempt"),
                lastCountCheck = ms("lastCountCheck"), observedCount = prefs.getInt("observedCount", -1).takeIf { it >= 0 }, lastSyncError = currentSyncError(),
                lastCountError = currentCountError(), lastPhotoError = lastPhotoError()?.text("message"), lastPhotoErrorAt = lastPhotoError()?.t),
            now = FrameApi.Now(shownStamp = shownAt, collage = slide?.collage == true, pair = slide?.pair == true, starred = slide?.photos?.any { favorites.isFavorite(it.id) } == true,
                caption = slide?.let { FrameCaption.groupedDates(it.photos).replace("\n", ", ") }.orEmpty(),
                slideFavorite = slide?.let { if (it.photos.size > 1) savedCollages.find(it.photos.map { p -> p.id }) != null else it.photos.any { p -> favorites.isFavorite(p.id) } } == true,
                playbackPaused = playbackPaused, photoLoading = photoLoading, photoTiles = FrameApi.tiles(photoTiles())),
            favorites = FrameApi.Favorites(count = count, fromGoogle = favorites.fromGoogle, percent = share.percent, perDay = perDay,
                returnDays = returnDays, shownToday = favoriteLog.on(today), shownLast7 = favoriteLog.lastDays(today, 7), shownTotal = favoriteLog.total(),
                countingSinceEpochDay = favoriteLog.firstDay(), distinctShown = favorites.ids.count { (playHistory[it]?.plays ?: 0) > 0 },
                frameStarCount = favorites.frameStars().size, starsNotInGoogle = starsNotInGoogle().second.lines().count { it.isNotBlank() },
                album = if (favoriteAlbumLink.isBlank()) null else FrameApi.FavoriteAlbum(favoriteAlbumTitle = favoriteAlbumTitle, photos = favoriteAlbum.size, live = lastMerge.live,
                    vetoedHere = favoriteAlbum.count { it.id in favorites.vetoed }, hidden = lastMerge.hidden, favoriteAlbumNote = favoriteAlbumNote.takeIf { it.isNotBlank() },
                    lastFavoriteSync = ms("lastFavoriteSync"), lastFavoriteCountCheck = ms("lastFavoriteCountCheck"))),
            settings = FrameApi.Settings(seconds = prefs.getInt("seconds", 30), brightness = prefs.getInt("brightness", 55), ambient = prefs.getBoolean("ambient", true),
                crop = prefs.getBoolean("crop", true), blurBackground = prefs.getBoolean("blurBackground", true), gentleTransitions = prefs.getBoolean("gentleTransitions", true),
                date = prefs.getBoolean("date", true), dateStyle = prefs.getString("dateStyle", DATE_ON_PICTURE).orEmpty(), pairs = prefs.getBoolean("pairs", true),
                schedule = prefs.getBoolean("schedule", false), sleepStart = prefs.getString("sleepStart", "22:00").orEmpty(), sleepEnd = prefs.getString("sleepEnd", "07:00").orEmpty(),
                gestures = prefs.getBoolean("gestures", true), starButton = prefs.getString("starButton", "pause").orEmpty(),
                holidayTheme = prefs.getString("holidayTheme", "off").orEmpty(), holidayActive = HolidayTheme.resolve(prefs.getString("holidayTheme", "off").orEmpty(), LocalDate.now()),
                recentPercent = prefs.getInt("recentPercent", 50), memoryDays = prefs.getInt("memoryDays", 14), recencyBias = Recency.of(prefs.getString("recencyBias", null)).id,
                skipBlurry = sharpness().id, favoriteShare = share.id, collages = prefs.getBoolean("collages", true), collageEvery = prefs.getInt("collageEvery", 20),
                collageThemes = CollageThemes.all.associate { "collageTheme_${it.id}" to (it.id in enabledThemes()) }, preload = preloadOn),
            deck = FrameApi.Deck(total = deck.total, shown = deck.shown, percentShown = deck.percentShown, unseen = deck.unseen, deckMs = deckMs),
            preload = FrameApi.Preload(state = if (!preloadOn) "disabled" else if (sleeping || !active) "inactive" else "active",
                entries = preloadEntries.map { FrameApi.PreloadEntry(takenMs = it.item.takenMs + it.item.offsetMs, status = it.status.name.lowercase()) }),
            collages = FrameApi.Collages(singles = collageCadence.singles,
                onScreen = if (slide?.collage == true) slide.photos.size else 0, lastCollageTheme = if (slide?.collage == true) chooser.lastCollageTheme else null,
                dates = if (slide?.collage == true) slide.photos.map { it.date().toString() }.distinct() else emptyList(),
                collagesChosen = chooser.collagesChosen, collageSkips = chooser.collageSkips, themeFallbacks = chooser.themeFallbacks),
            pairs = FrameApi.Pairs(orientation = if (frameOrientation() == FrameOrientation.PORTRAIT) "portrait" else "landscape", maxCropPercent = (PairSelection.MAX_CROP * 100).toInt()),
            device = FrameApi.Device(hardwareSleep = FramePower.hasScreenControl(this), deviceOwner = updater.isDeviceOwner(), lastGesture = events.last("gesture", "wave")?.let { if (it.text("action") == "next") "Next photo" else "Previous photo" },
                lastGestureAt = events.last("gesture", "wave")?.t, lastPowerEvent = events.last("power", "event")?.text("message"), nextWAKE = if (prefs.contains("nextWAKE")) ms("nextWAKE") else null),
            update = FrameApi.Update(status = updater.status, installAllowed = updater.installAllowed(), staged = updater.hasStaged(), updateResult = note("updateResult")),
            previewNote = note("previewNote"),
            albums = albums.mapIndexed { index, a ->
                FrameApi.AlbumRow(a.id, a.title, a.photos.size, photos.count { it.source == index }, a.syncedAt.takeIf { it > 0 }, a.weight) })
    }

    /** The diagnostics report: built only when it is asked for (the log download and /api/diagnostics), never for a page load or a poll. */
    private fun diagnosticsReport(): String {
        val preloadEntries=preloader.snapshot()
        val preloadSummary=if(!prefs.getBoolean("preload",true)) "Disabled" else if(sleeping || !active) "Waiting while frame is inactive" else "Ready: ${preloadEntries.count { it.status == PhotoPreloader.Status.READY }} · Loading: ${preloadEntries.count { it.status == PhotoPreloader.Status.LOADING }} · Queued: ${preloadEntries.count { it.status == PhotoPreloader.Status.QUEUED }} · Failed: ${preloadEntries.count { it.status == PhotoPreloader.Status.FAILED }}"

        fun time(key: String) = prefs.getLong(key, 0).let { if (it == 0L) "Not yet" else java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) }
        return listOf(
                "FrameRevive ${FrameWeb.VERSION}", buildReport(), "Android API ${android.os.Build.VERSION.SDK_INT}",
                "Playback paused: $playbackPaused",
                "Caption on screen: ${if (caption.visibility == View.VISIBLE) caption.text else "hidden"} (style ${prefs.getString("dateStyle",DATE_ON_PICTURE)})",
                "Main thread: ${mainStall.ifEmpty { "responsive" }}",
                "Photo mix: ${prefs.getInt("recentPercent",50)}% recent; favor newer: ${Recency.of(prefs.getString("recencyBias",null)).id}; memories +/-${prefs.getInt("memoryDays",14)} days",
                "Deck: ${PhotoDeck.stats(photos,playHistory).let { "${it.shown}/${it.total} shown (${it.percentShown}%), ${it.unseen} never shown" }}; deck build ${deckMs} ms",
                "Album sizes: ${photos.count { it.sized }} of ${photos.size} photos have one; ${sizeDisagreed.get()} of ${sizeChecked.get()} downloaded since start disagree about landscape or portrait; ${photos.count { it.video }} videos; ${photos.count { it.key.isNotEmpty() }} with a content key\n" +
                "Exact copies: ${duplicates.known} pictures known by md5, $duplicatesSkipped skipped because the same picture was shown in the last 30 days\n" +
                "Near-identical frames: ${hashes.size} photos hashed, $similarSkipped left out as repeats (threshold ${PhotoSimilarity.THRESHOLD}/64 bits within an event, exact repeats across events)",
                "Collages since start: ${chooser.collageReport()}",
                "Bursts: $burstEvents events of ${Bursts.MIN_EVENT}+ frames within ${Bursts.MAX_GAP_MS/60000} minutes; $burstHeld frames held back this cycle (${Bursts.KEEP} per event)",
                "Preloading: $preloadSummary",
                "Gentle transitions: ${prefs.getBoolean("gentleTransitions",true)}",
                lightReport(),
                "Collages: ${prefs.getBoolean("collages",true)}; every ${prefs.getInt("collageEvery",20)} photos; themes ${enabledThemes().joinToString()}",
                "Show pairs: ${prefs.getBoolean("pairs",true)}; frame ${if (frameOrientation() == FrameOrientation.PORTRAIT) "portrait" else "landscape"}",
                "Photo quality: ${qualityScores.size} scored · median ${qualityMedian()?.let { String.format("%.3f", it) } ?: "not yet"} · ${softCount()} kept out of every slide (skip blurry: ${sharpness().id})",
                "Sharpness, share of typical: ${PhotoQuality.bands(qualityScores.values, qualityMedian())?.let { b -> listOf("<12%","12-25%","25-40%","40-60%","60%+").zip(b).joinToString(" ") { (label, n) -> "$label=$n" } } ?: "not enough photos scored yet"}",
                "Sharpness on screen: ${lastSlide?.photos?.joinToString(", ") { p -> PhotoQuality.relative(qualityScores[p.id], qualityMedian())?.let { "${(it * 100).toInt()}% of typical" } ?: "not scored" } ?: "nothing shown yet"}",
                "Source: ${if (sharedLink.isNotBlank()) "Shared album" else "Signed-in album"}",
                "Photos: ${photos.size}; waiting: ${priorityIds.size}",
                "Last refresh: ${time("lastSuccessfulSync")}", "Last attempt: ${time("lastSyncAttempt")}",
                "Last count check: ${time("lastCountCheck")}",
                "Rejected controls requests, newest first: ${events.recent("api", 200).filter { it.contains("\"type\":\"rejected\"") }.take(3).let { r -> if (r.isEmpty()) "none" else r.joinToString("") { "\n  $it" } }}",
                "Next album attempt: ${if (prefs.contains("nextSyncAttemptAt")) time("nextSyncAttemptAt") else "on the hourly schedule"} (${syncAttempts} consecutive failures)", "Refreshing: ${syncing.get()}",
                "Refresh error: ${FrameDiagnostics.errorSummary(currentSyncError())}",
                "Count error: ${FrameDiagnostics.errorSummary(currentCountError())}",
                "Last photo error: ${FrameDiagnostics.errorSummary(lastPhotoError()?.text("message"))}",
                "Schedule enabled: ${prefs.getBoolean("schedule",false)}",
                "Hardware sleep: ${FramePower.hasScreenControl(this)}",
                "Gestures enabled: ${prefs.getBoolean("gestures",true)}",
                "Last gesture: ${events.last("gesture", "wave")?.t?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) } ?: "Not yet"}",
                "Private links and credentials omitted."
        ).joinToString("\n")
    }

    private fun remotePage(): String = FrameWeb.render(controlsState(), FrameApi.stateJson(apiSnapshot()))

    private fun controlsState(): FrameWeb.State {
        val flags = mutableSetOf<String>()
        if(prefs.getBoolean("collages",true)) flags += "collages"
        if(prefs.getBoolean("pairs",true)) flags += "pairs"
        if(prefs.getBoolean("preload",true)) flags += "preload"
        for (theme in CollageThemes.all) if (theme.id in enabledThemes()) flags += "collageTheme_${theme.id}"
        for (name in listOf("schedule", "crop", "date", "gestures", "blurBackground", "gentleTransitions", "ambient")) {
            if (prefs.getBoolean(name, name == "date" || name == "gestures" || name == "blurBackground" || name == "gentleTransitions" || name == "ambient" || name == "crop")) flags += name
        }
        if (FramePower.hasScreenControl(this)) flags += "hardwareSleep"
        if (updater.isDeviceOwner()) flags += "deviceOwner"
        val stars = starsNotInGoogle()
        // Only what the page's own forms and cards need at load; everything live comes from the typed state (apiSnapshot).
        val text = mapOf(
            "holidayTheme" to prefs.getString("holidayTheme", "off").orEmpty(),
            "recencyBias" to Recency.of(prefs.getString("recencyBias",null)).id, "skipBlurry" to sharpness().id, "memoryDays" to prefs.getInt("memoryDays",14).toString(),
            "recentPercent" to prefs.getInt("recentPercent",50).toString(), "memoryPercent" to (100-prefs.getInt("recentPercent",50)).toString(),
            "dateStyle" to prefs.getString("dateStyle",DATE_ON_PICTURE).orEmpty(),
            "starButton" to prefs.getString("starButton","pause").orEmpty(),
            "favoriteShare" to favoriteShare().id, "favoritesBackup" to favorites.export(), "savedCollages" to savedCollagesLines(),
            "frameStarCount" to stars.first.toString(), "starsNotInGoogle" to stars.second,
            "deckSummary" to PhotoDeck.stats(photos,playHistory).let { s ->
                "Deck: ${s.total} photos · ${s.shown} shown (${s.percentShown}%) · ${s.unseen} never shown · built in ${deckMs} ms" },
            "collageEvery" to prefs.getInt("collageEvery",20).toString(),
            "seconds" to prefs.getInt("seconds",30).toString(), "brightness" to prefs.getInt("brightness",55).toString(),
            "sleepStart" to prefs.getString("sleepStart","22:00").orEmpty(), "sleepEnd" to prefs.getString("sleepEnd","07:00").orEmpty(),
            "bookmark" to stableUrl, "hostnameStatus" to (localName?.status ?: "Local hostname unavailable"), "fingerprint" to tlsFingerprint,
        )
        return FrameWeb.State(text, flags, recoveryHtml=RecoveryGuide.html(),
            albumHtml=runCatching { albumCardHtml() }.getOrDefault(""))
    }

    private fun applyRemote(fields: Map<String, String>, throwFailures: Boolean = false): String {
        return try {
            when (fields["action"]) {
                "allowInstalls" -> { handler.post { try { updater.allowInstalls() } catch (_: Exception) { updater.reportFailure() } }; "Opening Android's install permission setting on the frame. Approve there, then return to FrameRevive." }
                "installApk" -> { handler.post { try { updater.install() } catch (e: Exception) { updater.reportFailure(e) } }; "Request sent. Check Update status and confirm Android's prompt on the frame." }
                "discardApk" -> updater.discard()
                "releaseOwner" -> {
                    handler.post {
                        try {
                            val dpm = getSystemService(android.app.admin.DevicePolicyManager::class.java)
                            require(dpm.isDeviceOwnerApp(packageName)) { "This frame is not run by FrameRevive as device owner." }
                            dpm.clearDeviceOwnerApp(packageName)
                        } catch (e: Exception) { updater.reportFailure(e) }
                    }
                    "Device owner released. Android asks for confirmation again on the next update."
                }
                "sharedAlbum" -> {
                    val link = fields["sharedLink"]?.trim().orEmpty()
                    require(link.length in 1..2048)
                    if (albums.any { it.link == link }) return "That album is already connected."
                    if (albums.size >= AlbumReads.MAX_ALBUMS) return "At most ${AlbumReads.MAX_ALBUMS} albums can be connected. Remove one first."
                    if (syncing.get()) return "An album check is already running. Try again when it finishes."
                    handler.post { addAlbum(link) }
                    "Reading the new album without account cookies. It joins the others when the read succeeds; the albums already connected keep playing."
                }
                "albumWeight" -> {
                    // A refusal is thrown, not returned, so the page's slider goes back to where it was and shows why.
                    val id = fields["albumId"]?.trim().orEmpty()
                    require(id.length in 1..16) { "Choose an album." }
                    val weight = requireNotNull(AlbumReads.weight(fields["weight"])) { "Choose a weight from ${AlbumReads.MIN_WEIGHT} to ${AlbumReads.MAX_WEIGHT.toInt()}." }
                    val target = albums.firstOrNull { it.id == id }
                    require(target != null) { "That album is not connected." }
                    handler.post { setAlbumWeight(id, weight) }
                    "Each photo of ${target.title} now comes up about $weight times as often as a photo of an album at weight 1."
                }
                "removeAlbum" -> {
                    val id = fields["albumId"]?.trim().orEmpty()
                    require(id.length in 1..16)
                    val target = albums.firstOrNull { it.id == id } ?: return "That album is not connected."
                    if (syncing.get()) return "An album check is already running. Try again when it finishes."
                    handler.post { removeAlbum(id) }
                    "Removing ${target.title}. Its photos leave the slideshow now; their play history is kept for 30 days."
                }
                "importSession", "loadAlbums", "selectAlbum" -> "Signed-in session setup has been retired. Connect a shared album link that opens without signing in. Existing saved-session playback is unchanged."
                "save" -> {
                    // Each section of the controls page saves only its own fields, marked by a hidden field, so a page
                    // that lacks a section can never reset it. A form without any marker changes nothing in these.
                    val changingSleep = fields["sleepSettings"] == "1"
                    val changingPlayback = fields["playbackSettings"] == "1"
                    val changingBrightness = fields["brightnessSettings"] == "1"
                    val changingHoliday = fields["holidaySettings"] == "1"
                    val start = if (changingSleep) SettingsInput.time(fields, "sleepStart", "Use a sleep time like 22:00.") else LocalTime.parse(prefs.getString("sleepStart", "22:00"))
                    val end = if (changingSleep) SettingsInput.time(fields, "sleepEnd", "Use a wake time like 07:00.") else LocalTime.parse(prefs.getString("sleepEnd", "07:00"))
                    require(start != end) { "Choose different sleep and wake times." }
                    val seconds = if (changingPlayback) SettingsInput.int(fields, "seconds", 10..300, "Choose 10 to 300 seconds per photo.") else prefs.getInt("seconds", 30)
                    val brightness = if (changingBrightness) SettingsInput.int(fields, "brightness", 5..100, "Choose 5 to 100 percent brightness.") else prefs.getInt("brightness",55)
                    val changingMix=fields["mixSettings"] == "1"
                    val memoryDays=if(changingMix) SettingsInput.int(fields, "memoryDays", 0..60, "Choose 0 to 60 days for the memory window.") else prefs.getInt("memoryDays",14)
                    val recentPercent=if(changingMix) SettingsInput.int(fields, "recentPercent", 0..100, "Choose 0 to 100 percent recent photos.") else prefs.getInt("recentPercent",50)
                    val collageEvery=if(changingMix) SettingsInput.int(fields, "collageEvery", 5..100, "Choose 5 to 100 photos between collages.") else prefs.getInt("collageEvery",20)
                    // Each theme is a checkbox of its own; at least one stays on so collages always have a source.
                    val themeOn = CollageThemes.all.associate { it.id to (if(changingMix) fields.containsKey("collageTheme_${it.id}") else prefs.getBoolean("collageTheme_${it.id}",true)) }
                        .let { chosen -> if(chosen.values.none { it }) chosen + (CollageThemes.DAY.id to true) else chosen }
                    val holidayTheme = (if (changingHoliday) fields["holidayTheme"] else null) ?: prefs.getString("holidayTheme", "off").orEmpty()
                    require(holidayTheme in HolidayTheme.labels) { "Choose a holiday theme from the list." }
                    val wasSleeping = FramePower.shouldSleep(this) || sleeping
                    val plannedBefore = plannedSlots()
                    val edit = prefs.edit()
                    if (changingSleep) edit.putString("sleepStart",start.toString()).putString("sleepEnd",end.toString()).putBoolean("schedule",fields.containsKey("schedule"))
                    if (changingPlayback) edit.putBoolean("crop",fields.containsKey("crop")).putBoolean("date",fields.containsKey("date")).putInt("seconds",seconds)
                    if (changingBrightness) edit.putInt("brightness",brightness)
                    if (changingHoliday) edit.putString("holidayTheme", holidayTheme)
                    if (fields["transitionSettings"] == "1") edit.putBoolean("gentleTransitions",fields.containsKey("gentleTransitions"))
                    if (fields["ambientSettings"] == "1") edit.putBoolean("ambient",fields.containsKey("ambient"))
                    if (fields["dateSettings"] == "1") edit.putString("dateStyle",
                        if (fields["dateStyle"] == DATE_UNDER_GROUP) DATE_UNDER_GROUP else DATE_ON_PICTURE)
                    if (fields["backgroundSettings"] == "1") edit.putBoolean("blurBackground",fields.containsKey("blurBackground"))
                    if (fields["gestureSettings"] == "1") edit.putBoolean("gestures",fields.containsKey("gestures"))
                    if(changingMix && fields.containsKey("favoriteShare")) edit.putString("favoriteShare", FavoriteShare.of(fields["favoriteShare"]).id)
                    if (fields["starSettings"] == "1") edit.putString("starButton",if (fields["starButton"] == "favorite") "favorite" else "pause")
                    if (fields["pairSettings"] == "1") edit.putBoolean("pairs",fields.containsKey("pairs"))
                    if(changingMix) edit.putString("recencyBias",Recency.of(fields["recencyBias"]).id).putString("skipBlurry",Sharpness.of(fields["skipBlurry"]).id).putInt("memoryDays",memoryDays).putInt("recentPercent",recentPercent)
                        .putBoolean("collages",fields.containsKey("collages")).putInt("collageEvery",collageEvery)
                        .remove("bursts").putBoolean("preload",fields.containsKey("preload"))
                    if(changingMix) themeOn.forEach { (id, on) -> edit.putBoolean("collageTheme_$id", on) }
                    edit.commit()
                    applyStarMode()
                    FramePower.schedule(this)
                    handler.postDelayed({
                        if (!closed) {
                            updateHoliday()
                            image.gentleTransitions = prefs.getBoolean("gentleTransitions",true)
                            applyBrightness(force = true)
                            image.blurredBackground = prefs.getBoolean("blurBackground",true)
                            image.fillScreen = prefs.getBoolean("crop",true)
                            refreshCaption(lastSlide)
                            caption.visibility = if (lastSlide?.collage != true && prefs.getBoolean("date",true)) View.VISIBLE else View.GONE
                            if(changingMix || plannedSlots() != plannedBefore) { generation++; setPhotoLoading(false); chooser.forgetCollagePlan(); rebuild(); planPreloads(); scheduleAdvance(prefs.getInt("seconds",30)*1000L) }
                            checkSchedule(wakeFromSchedule = wasSleeping)
                        }
                    }, 1000)
                    "Settings saved."
                }
                "previewCollage" -> {
                    if(!active || sleeping) return "Wake the frame before previewing a collage."
                    // A same-day collage draws photos that are usually not cached yet, so the preview waits for
                    // them the way playback does instead of quietly substituting photos from other days.
                    val count=CollageCadence.MAX_PHOTOS
                    fun attempt(tries:Int) {
                        handler.post {
                            try {
                                if(!active || closed || sleeping) return@post
                                val ctx=slideContext()
                                val plan=chooser.previewCollage(ctx,count)
                                if(plan.photos.size in CollageCadence.MIN_PHOTOS..CollageCadence.MAX_PHOTOS) {
                                    handler.removeCallbacks(advance)
                                    slideCause = "preview"
                                    showSlide(FrameSlide(plan.photos),fromHistory=true)
                                    prefs.edit().putString("previewNote", plan.notes.joinToString("; ") + " -> ${plan.themeId} ${plan.photos.size}").apply()
                                    return@post
                                }
                                if(tries > 0) {
                                    preloader.plan(chooser.previewPool(ctx,count))
                                    handler.postDelayed({ attempt(tries-1) },3000)
                                }
                                prefs.edit().putString("previewNote", plan.notes.joinToString("; ") + " tries=$tries").apply()
                            } catch (e: Exception) { prefs.edit().putString("previewNote", "error: ${e.message}").apply() }
                        }
                    }
                    preloader.plan(chooser.previewPool(slideContext(),count))
                    attempt(12)
                    "Choosing a collage of up to $count photos. Its photos may need up to half a minute to download."
                }
                "favorite" -> favoriteSlide("web")
                "flag" -> lastSlide?.let { slide ->
                    events.emit("flag", "photo", mapOf("mode" to slide.mode.name, "shownMsAgo" to (System.currentTimeMillis() - shownAt), "photos" to slide.photos.map(::photoTrail), "median" to qualityMedian(), "sharpness" to prefs.getString("skipBlurry", null)))
                    "Flagged. The photo and its scores are in the log."
                } ?: "No photo is on screen yet."
                "deleteCollage" -> if (savedCollages.delete(fields["id"].orEmpty())) "Saved collage deleted." else "That saved collage is already gone."
                "importFavorites" -> { val added = favorites.import(fields["favoritesImport"].orEmpty()); saveFavorites(); handler.post { updateFavoriteBadge() }; "Imported $added new favorites." }
                "favoritesAlbum" -> {
                    val link = fields["favoritesLink"]?.trim().orEmpty()
                    require(link.length <= 2048)
                    if (link.isEmpty()) { disconnectFavoriteAlbum(); "Favorites album disconnected. Photos already starred stay on the list." }
                    else if (syncingFavorites.get()) "The favorites album is already being read. Try again when it finishes."
                    else { syncFavoriteAlbum(link); "Reading the favorites album. Its photos join the favorites when it finishes." }
                }
                "checkFavoritesAlbum" -> if (favoriteAlbumLink.isBlank()) "No favorites album is connected." else { syncFavoriteAlbum(); "Checking the favorites album again." }
                "pause" -> { handler.post { setPlaybackPaused(true, "web") }; "Slideshow paused." }
                "resume" -> { handler.post { setPlaybackPaused(false, "web") }; "Slideshow resumed." }
                "next" -> { handler.post { slideCause = "web"; showNext() }; "Advancing to the next photo." }
                "previous" -> { handler.post { slideCause = "web"; showPrevious() }; "Returning to the previous displayed photo, if available." }
                "refresh" -> { handler.post { startPass(0, evenIfAsleep = true); syncFavoriteAlbum() }; "Refreshing your albums; the slideshow will keep playing." }
                else -> "Unknown action."
            }
        } catch (e: Exception) { if (throwFailures) throw e; "Could not save. Use valid times, 10–300 seconds, 1–2000 recent photos, a 0–60 day memory window, and a 0–100 mix." }
    }
    override fun onDestroy() { image.release(); closed = true; localName?.close(); remote?.close(); handler.removeCallbacksAndMessages(null); preloader.close(); images.shutdownNow(); network.shutdownNow(); super.onDestroy() }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FrameUpdater.INSTALL_REQUEST) updater.finished(resultCode)
    }
}
