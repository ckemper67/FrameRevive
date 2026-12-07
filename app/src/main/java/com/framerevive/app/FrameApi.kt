package com.framerevive.app

/**
 * The controls page's JSON interface, behind the same HTTPS address and management key as the page.
 *
 *   GET  /api/state                what the live parts of the page show
 *   GET  /api/diagnostics          the diagnostics report (text), fetched when it is wanted so a poll stays cheap
 *   POST /api/settings/<section>   save one whole settings section (form-encoded body, as the page's forms send)
 *   POST /api/action/<name>        run one action (next, previous, pause, resume, favorite, refresh, ...)
 *
 * Requests are form-encoded, so the rules of the page's forms are unchanged: a checkbox is on when its field is present.
 * Replies are JSON of the form {"ok":true,"message":"..."}. This object holds no Android code, so it is tested directly.
 */
object FrameApi {
    data class Reply(val status: Int, val json: String)
    /** What running an action did: [ok] is false when the server refused or failed it. */
    data class Outcome(val ok: Boolean, val message: String)

    /** The fields of one settings section. A section is saved whole: every [required] field must be sent, because the server
     *  would otherwise fall back to a default and silently reset it. Checkboxes are never required; absent means off. */
    class Section(val marker: String, val required: Set<String>, val fields: Set<String>, val checkboxes: Set<String>, val prefixes: Set<String> = emptySet())

    private fun section(marker: String, required: Set<String> = emptySet(), checkboxes: Set<String> = emptySet(), prefixes: Set<String> = emptySet()) =
        Section(marker, required, required + checkboxes, checkboxes, prefixes)

    val sections: Map<String, Section> = mapOf(
        "playback" to section("playbackSettings", setOf("seconds"), setOf("crop", "date")),
        "brightness" to section("brightnessSettings", setOf("brightness")),
        "ambient" to section("ambientSettings", checkboxes = setOf("ambient")),
        "background" to section("backgroundSettings", checkboxes = setOf("blurBackground")),
        "transition" to section("transitionSettings", checkboxes = setOf("gentleTransitions")),
        "date" to section("dateSettings", setOf("dateStyle")),
        "pair" to section("pairSettings", checkboxes = setOf("pairs")),
        "sleep" to section("sleepSettings", setOf("sleepStart", "sleepEnd"), setOf("schedule")),
        "gesture" to section("gestureSettings", checkboxes = setOf("gestures")),
        "star" to section("starSettings", setOf("starButton")),
        "holiday" to section("holidaySettings", setOf("holidayTheme")),
        "mix" to section("mixSettings",
            setOf("recentPercent", "memoryDays", "recencyBias", "skipBlurry", "favoriteShare", "collageEvery"),
            setOf("collages", "preload"), prefixes = setOf("collageTheme_")),
    )

    /** The sections as the page's script needs them to build an auto-save request: each one's fields, which of them are checkboxes (off when absent),
     *  and the prefixes of fields that come in a set (one per collage theme, all checkboxes). */
    fun sectionsJson(): String = encode(sections.mapValues { (_, s) ->
        linkedMapOf("fields" to s.fields.sorted(), "checkboxes" to s.checkboxes.sorted(), "prefixes" to s.prefixes.sorted()) })

    /** Actions the API runs. "save" is not here (settings go through their own section) and neither is the APK upload. */
    val actions = setOf("next", "previous", "pause", "resume", "favorite", "flag", "refresh", "sharedAlbum", "removeAlbum", "albumWeight", "favoritesAlbum", "checkFavoritesAlbum",
        "deleteCollage", "importFavorites", "previewCollage", "allowInstalls", "installApk", "discardApk", "releaseOwner")
    /** The only parameters an action may carry. */
    private val actionParameters = setOf("sharedLink", "favoritesLink", "favoritesImport", "id", "albumId", "weight")

    // ---- The state: data only. Numbers, booleans, ids and times; the wording belongs to the page. ----
    //
    // Names follow the app's own: the preference key where the value is stored (lastSuccessfulSync, playbackPaused, nextWAKE), otherwise the
    // form field, flag or state key the page already uses (photoCount, slideFavorite, shownStamp), otherwise the name in the code (deckMs,
    // collagesChosen). A name with no counterpart is a derived value and says what it is. Every last*, *At and nextWAKE value is milliseconds
    // since 1970, exactly as stored, and null when it has not happened.

    /** One clickable area of the picture on screen, as shares of its width and height, with the Google Photos address it opens. */
    data class Tile(val left: Double, val top: Double, val right: Double, val bottom: Double, val url: String)
    data class Health(val needsSetup: Boolean, val legacySession: Boolean, val shared: Boolean, val syncing: Boolean, val busy: Boolean, val setupMessage: String?)
    /** One connected album: its [id] (what removing it takes), [photos] it holds, how many of them are [inPool] (the rest are copies of an earlier album's), and when it was [lastRead]. It carries no link. */
    data class AlbumRow(val id: String, val title: String, val photos: Int, val inPool: Int, val lastRead: Long?, val weight: Double)
    data class Album(val title: String, val sharedLink: String?, val photoCount: Int, val pending: Int, val lastSuccessfulSync: Long?, val lastSyncAttempt: Long?, val lastCountCheck: Long?,
                     val observedCount: Int?, val lastSyncError: String?, val lastCountError: String?, val lastPhotoError: String?, val lastPhotoErrorAt: Long?)
    /** What is on screen. [caption] is the dates the frame shows, as it shows them; [collage] and [pair] are false for a single photo; [starred] is true when
     *  any photo on screen is a favorite, and [slideFavorite] when the Favorite button would remove it (for a collage, when it is a saved collage). */
    data class Now(val shownStamp: Long, val caption: String, val collage: Boolean, val pair: Boolean, val starred: Boolean, val slideFavorite: Boolean, val playbackPaused: Boolean,
                   val photoLoading: Boolean, val photoTiles: List<Tile>)
    /** The favorites album as last read. [live] shows as favorites, [hidden] is how many copies in the main album are hidden so nothing shows twice,
     *  [vetoedHere] is how many were un-starred on the frame, and [favoriteAlbumNote] says why the last read failed. */
    data class FavoriteAlbum(val favoriteAlbumTitle: String, val photos: Int, val live: Int, val hidden: Int, val vetoedHere: Int,
                             val favoriteAlbumNote: String?, val lastFavoriteSync: Long?, val lastFavoriteCountCheck: Long?)
    /** [perDay] is how many favorites the share puts on screen a day and [returnDays] how often each one comes back; both null when not applicable.
     *  [shownToday], [shownLast7] and [shownTotal] come from the favorites log, counted since [countingSinceEpochDay]. */
    data class Favorites(val count: Int, val fromGoogle: Int, val percent: Int, val perDay: Double?, val returnDays: Double?,
                         val shownToday: Int, val shownLast7: Int, val shownTotal: Int, val countingSinceEpochDay: Long?, val distinctShown: Int,
                         val frameStarCount: Int, val starsNotInGoogle: Int, val album: FavoriteAlbum?)
    data class Settings(val seconds: Int, val brightness: Int, val ambient: Boolean, val crop: Boolean, val blurBackground: Boolean, val gentleTransitions: Boolean,
                        val date: Boolean, val dateStyle: String, val pairs: Boolean, val schedule: Boolean, val sleepStart: String, val sleepEnd: String,
                        val gestures: Boolean, val starButton: String, val holidayTheme: String, val holidayActive: String, val recentPercent: Int,
                        val memoryDays: Int, val recencyBias: String, val skipBlurry: String, val favoriteShare: String, val collages: Boolean,
                        val collageEvery: Int, val collageThemes: Map<String, Boolean>, val preload: Boolean)
    data class Deck(val total: Int, val shown: Int, val percentShown: Int, val unseen: Int, val deckMs: Long)
    /** [takenMs] is the photo's capture time with its offset; [status] is queued, loading, ready or failed. */
    data class PreloadEntry(val takenMs: Long, val status: String)
    /** [state] is "disabled", "inactive" (the frame is asleep) or "active". */
    data class Preload(val state: String, val entries: List<PreloadEntry>)
    data class Collages(val singles: Int, val onScreen: Int, val lastCollageTheme: String?, val dates: List<String>,
                        val collagesChosen: Int, val collageSkips: Int, val themeFallbacks: Int)
    /** [orientation] is "portrait" or "landscape"; [maxCropPercent] is the most a photo is cropped to make a pair fill the screen. */
    data class Pairs(val orientation: String, val maxCropPercent: Int)
    data class Device(val hardwareSleep: Boolean, val deviceOwner: Boolean, val lastGesture: String?, val lastGestureAt: Long?, val lastPowerEvent: String?, val nextWAKE: Long?)
    /** [status] is the updater's own progress message, produced as it works. */
    data class Update(val status: String, val installAllowed: Boolean, val staged: Boolean, val updateResult: String?)
    data class Snapshot(val version: String, val timeMs: Long, val zoneId: String, val zoneOffsetSeconds: Int, val health: Health, val album: Album, val now: Now,
                        val favorites: Favorites, val settings: Settings, val deck: Deck, val preload: Preload, val collages: Collages, val pairs: Pairs,
                        val device: Device, val update: Update, val previewNote: String?, val build: String = "",
                        /** Every connected album, in play order. [album] is still the first one, for callers written before there were several. */
                        val albums: List<AlbumRow> = emptyList())

    /** The snapshot as JSON. It has no field for the controls address, the certificate fingerprint, the favorites backup or the lists of starred
     *  photos and saved collages. The album's own link ([Album.sharedLink], which carries its share key, as on the page) is the one address with a key in it;
     *  the Google Photos address of each photo on screen ([Now.photoTiles]) is the library address and has none. */
    fun stateJson(s: Snapshot): String = encode(linkedMapOf(
        "ok" to true, "version" to s.version, "build" to s.build, "timeMs" to s.timeMs, "zoneId" to s.zoneId, "zoneOffsetSeconds" to s.zoneOffsetSeconds,
        "health" to s.health.fields(), "album" to s.album.fields(), "now" to s.now.fields(), "favorites" to s.favorites.fields(), "settings" to s.settings.fields(),
        "deck" to s.deck.fields(), "preload" to linkedMapOf("state" to s.preload.state, "entries" to s.preload.entries.map { linkedMapOf("takenMs" to it.takenMs, "status" to it.status) }),
        "collages" to s.collages.fields(), "pairs" to s.pairs.fields(), "device" to s.device.fields(), "update" to s.update.fields(),
        "previewNote" to s.previewNote,
        "albums" to s.albums.map { linkedMapOf("id" to it.id, "title" to it.title, "photos" to it.photos, "inPool" to it.inPool, "lastRead" to it.lastRead, "weight" to it.weight) }))

    private fun Health.fields() = linkedMapOf("needsSetup" to needsSetup, "legacySession" to legacySession, "shared" to shared, "syncing" to syncing, "busy" to busy, "setupMessage" to setupMessage)
    private fun Album.fields() = linkedMapOf("title" to title, "sharedLink" to sharedLink, "photoCount" to photoCount, "pending" to pending, "lastSuccessfulSync" to lastSuccessfulSync, "lastSyncAttempt" to lastSyncAttempt,
        "lastCountCheck" to lastCountCheck, "observedCount" to observedCount, "lastSyncError" to lastSyncError, "lastCountError" to lastCountError, "lastPhotoError" to lastPhotoError,
        "lastPhotoErrorAt" to lastPhotoErrorAt)
    private fun Now.fields() = linkedMapOf("shownStamp" to shownStamp, "caption" to caption, "collage" to collage, "pair" to pair, "starred" to starred, "slideFavorite" to slideFavorite,
        "playbackPaused" to playbackPaused, "photoLoading" to photoLoading,
        "photoTiles" to photoTiles.map { linkedMapOf("left" to it.left, "top" to it.top, "right" to it.right, "bottom" to it.bottom, "url" to it.url) })
    private fun Favorites.fields() = linkedMapOf("count" to count, "fromGoogle" to fromGoogle, "percent" to percent, "perDay" to perDay, "returnDays" to returnDays,
        "shownToday" to shownToday, "shownLast7" to shownLast7, "shownTotal" to shownTotal, "countingSinceEpochDay" to countingSinceEpochDay, "distinctShown" to distinctShown,
        "frameStarCount" to frameStarCount, "starsNotInGoogle" to starsNotInGoogle,
        "album" to album?.let { linkedMapOf("favoriteAlbumTitle" to it.favoriteAlbumTitle, "photos" to it.photos, "live" to it.live, "hidden" to it.hidden, "vetoedHere" to it.vetoedHere,
            "favoriteAlbumNote" to it.favoriteAlbumNote, "lastFavoriteSync" to it.lastFavoriteSync, "lastFavoriteCountCheck" to it.lastFavoriteCountCheck) })
    /** [collageThemes] holds one entry per theme under its preference key, collageTheme_day and so on, and is written out beside the other settings. */
    private fun Settings.fields(): Map<String, Any?> = linkedMapOf<String, Any?>("seconds" to seconds, "brightness" to brightness, "ambient" to ambient, "crop" to crop, "blurBackground" to blurBackground,
        "gentleTransitions" to gentleTransitions, "date" to date, "dateStyle" to dateStyle, "pairs" to pairs, "schedule" to schedule, "sleepStart" to sleepStart, "sleepEnd" to sleepEnd,
        "gestures" to gestures, "starButton" to starButton, "holidayTheme" to holidayTheme, "holidayActive" to holidayActive, "recentPercent" to recentPercent,
        "memoryDays" to memoryDays, "recencyBias" to recencyBias, "skipBlurry" to skipBlurry, "favoriteShare" to favoriteShare, "collages" to collages,
        "collageEvery" to collageEvery, "preload" to preload) + collageThemes
    private fun Deck.fields() = linkedMapOf("total" to total, "shown" to shown, "percentShown" to percentShown, "unseen" to unseen, "deckMs" to deckMs)
    private fun Collages.fields() = linkedMapOf("singles" to singles, "onScreen" to onScreen, "lastCollageTheme" to lastCollageTheme, "dates" to dates,
        "collagesChosen" to collagesChosen, "collageSkips" to collageSkips, "themeFallbacks" to themeFallbacks)
    private fun Pairs.fields() = linkedMapOf("orientation" to orientation, "maxCropPercent" to maxCropPercent)
    private fun Device.fields() = linkedMapOf("hardwareSleep" to hardwareSleep, "deviceOwner" to deviceOwner, "lastGesture" to lastGesture, "lastGestureAt" to lastGestureAt,
        "lastPowerEvent" to lastPowerEvent, "nextWAKE" to nextWAKE)
    private fun Update.fields() = linkedMapOf("status" to status, "installAllowed" to installAllowed, "staged" to staged, "updateResult" to updateResult)

    /** How many favorites the share puts on screen a day, and how many days pass before a given favorite comes back; both null when the share is off,
     *  there are no favorites, or no slot is left for them. A list shorter than the day's favorite slots shows each one at most once a day. */
    fun favoritePace(count: Int, percent: Int, slotsPerDay: Double): Pair<Double?, Double?> {
        if (percent <= 0 || count <= 0) return null to null
        val perDay = (slotsPerDay * percent / 100.0).coerceAtMost(count.toDouble()).coerceAtLeast(0.0)
        return if (perDay <= 0.0) null to null else perDay to count / perDay
    }

    /** Parses the page's tile lines (`left,top,right,bottom,address`) into [Tile]s, skipping any line that is not one. */
    fun tiles(lines: String): List<Tile> = lines.lines().mapNotNull { line ->
        val p = line.split(',', limit = 5)
        val n = p.take(4).mapNotNull { it.toDoubleOrNull() }
        if (p.size == 5 && n.size == 4 && p[4].startsWith("https://")) Tile(n[0], n[1], n[2], n[3], p[4]) else null
    }

    /** A JSON value: null, Boolean, Number, String, a list or a map of those. Non-finite numbers become null. */
    fun encode(value: Any?): String = when (value) {
        null -> "null"
        is Boolean -> value.toString()
        is Double -> if (value.isFinite()) value.toString() else "null"
        is Float -> if (value.isFinite()) value.toString() else "null"
        is Number -> value.toString()
        is String -> quote(value)
        is Map<*, *> -> value.entries.joinToString(",", "{", "}") { "${quote(it.key.toString())}:${encode(it.value)}" }
        is Iterable<*> -> value.joinToString(",", "[", "]") { encode(it) }
        else -> throw IllegalArgumentException("Cannot encode ${value::class.java.simpleName}.")
    }

    /** The fields to hand the save handler for one section: only that section's own fields and its marker, whatever the body held.
     *  Throws [IllegalArgumentException] naming what is wrong. */
    fun settingsFields(sectionName: String, body: Map<String, String>): Map<String, String> {
        val spec = sections[sectionName] ?: throw IllegalArgumentException("Unknown settings section.")
        val missing = spec.required.filter { body[it].isNullOrBlank() }
        require(missing.isEmpty()) { "Send the whole section; missing ${missing.joinToString()}." }
        val own = body.filterKeys { name -> name in spec.fields || spec.prefixes.any { name.startsWith(it) } }
        return own + mapOf("action" to "save", spec.marker to "1")
    }

    fun actionFields(name: String, body: Map<String, String>): Map<String, String> {
        require(name in actions) { "Unknown action." }
        return body.filterKeys { it in actionParameters } + ("action" to name)
    }

    /** Routes one API request. [route] is the path after "/api/". [apply] runs the page's save or action handler, throwing on failure. */
    fun handle(method: String, route: String, body: Map<String, String>, state: () -> Snapshot, apply: (Map<String, String>) -> Outcome, diagnostics: () -> String = { "" }): Reply {
        fun error(status: Int, message: String) = Reply(status, "{\"ok\":false,\"message\":${quote(message)}}")
        val parts = route.trim('/').split('/')
        return try {
            when {
                parts == listOf("diagnostics") -> if (method == "GET") Reply(200, "{\"ok\":true,\"diagnostics\":${quote(diagnostics())}}") else error(405, "Use GET for the diagnostics.")
                parts == listOf("state") -> if (method == "GET") Reply(200, stateJson(state())) else error(405, "Use GET for the state.")
                parts.size == 2 && parts[0] == "settings" -> if (method == "POST") outcome(apply(settingsFields(parts[1], body))) else error(405, "Use POST to save settings.")
                parts.size == 2 && parts[0] == "action" -> if (method == "POST") outcome(apply(actionFields(parts[1], body))) else error(405, "Use POST to run an action.")
                else -> error(404, "Not found.")
            }
        } catch (e: IllegalArgumentException) { error(if (e.message == "Unknown settings section." || e.message == "Unknown action.") 404 else 400, e.message.orEmpty())
        } catch (_: Exception) { error(500, "The frame could not read its state.") }
    }

    /** One line for the log of changes made through the API, or null for a request that changes nothing (a read). Settings values are
     *  logged as sent, since they are numbers, times and choices; an action logs only the names of its parameters, never a link or an import. */
    fun logLine(method: String, route: String, fields: Map<String, String>, status: Int, json: String): String? {
        if (method != "POST") return null
        val parts = route.trim('/').split('/')
        val sent = when {
            parts.size == 2 && parts[0] == "settings" -> sections[parts[1]]?.let { spec -> fields.filterKeys { it in spec.fields || spec.prefixes.any { p -> it.startsWith(p) } }.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value.take(40)}" } } ?: ""
            parts.size == 2 && parts[0] == "action" -> fields.keys.filter { it in actionParameters }.sorted().joinToString(" ").let { if (it.isEmpty()) "" else "with $it" }
            else -> return null
        }
        val reason = if (status == 200) "" else Regex("\"message\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)?.take(80)?.let { " ($it)" }.orEmpty()
        return "${parts[0]}/${parts[1]} $sent -> $status$reason".replace("  ", " ")
    }

    /** What to tell the caller about a failed save. A refusal the handler wrote itself ("Choose 10 to 300 seconds per photo.") is passed on;
     *  anything else (a number that did not parse, a time that did not) gets the general message. */
    fun failureMessage(e: Exception): String {
        val message = e.message
        val ours = (e is IllegalArgumentException && e !is NumberFormatException) || e is IllegalStateException
        return if (ours && !message.isNullOrBlank() && message != "Failed requirement.") message else "Could not save. Check the values and try again."
    }

    private fun outcome(o: Outcome) = Reply(if (o.ok) 200 else 400, "{\"ok\":${o.ok},\"message\":${quote(o.message)}}")

    /** A JSON string literal. Escapes quotes, backslashes, control characters, the two line separators that break JavaScript, and < > & so the text is safe inside a script element. */
    fun quote(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c == '<' || c == '>' || c == '&' -> append("\\u%04x".format(c.code))
            c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
