package com.framerevive.app

import org.junit.Assert.*
import org.junit.Test

class FrameApiTest {
    private val page0 = FrameWeb.State(emptyMap(), emptySet())
    private fun sample(title: String = "Family", caption: String = "March 4, 2021") = StateFixture.sample(title, caption)
    private val empty = sample()
    private val TILE_URL = StateFixture.TILE_URL
    private fun ok(message: String = "done") = FrameApi.Outcome(true, message)
    private fun badRequest(block: () -> Unit): String = try { block(); fail("expected a refusal"); "" } catch (e: IllegalArgumentException) { e.message.orEmpty() }

    @Test fun theStateIsTypedDataNotWorkedSentences() {
        val json = FrameApi.stateJson(sample())
        listOf("\"photoCount\":3204", "\"pending\":2", "\"playbackPaused\":false", "\"lastSuccessfulSync\":null", "\"observedCount\":null", "\"seconds\":30",
            "\"collageTheme_day\":true", "\"collageTheme_outing\":false", "\"favoriteShare\":\"some\"", "\"zoneOffsetSeconds\":-28800", "\"perDay\":null",
            "\"photoTiles\":[{\"left\":0.0,\"top\":0.0,\"right\":1.0,\"bottom\":1.0,\"url\":\"$TILE_URL\"}]").forEach { assertTrue(it, json.contains(it)) }
    }

    @Test fun theStateHasNoFieldForTheKeyTheLinksTheFingerprintOrTheLists() {
        val json = FrameApi.stateJson(sample())
        listOf("bookmark", "albumLink", "fingerprint", "favoritesBackup", "savedCollages", "token").forEach { assertFalse(it, json.contains(it, ignoreCase = true)) }
        assertFalse("no album share key travels in the state", json.contains("key="))
        assertTrue("the album link is the one other address", json.contains("\"sharedLink\":\"https://photos.app.goo.gl/FixtureAlbum\""))
    }

    @Test fun ownerTextCannotBreakTheJson() {
        val nasty = "quote \" slash \\ line\nnext\ttab \u2028 sep \u0001 ctl </script>"
        val json = FrameApi.stateJson(sample(title = nasty, caption = nasty))
        assertFalse("no raw newline", json.contains('\n')); assertFalse(json.contains('\u2028')); assertFalse(json.contains('\u0001'))
        assertFalse("safe inside a script element", json.contains("</script>")); assertFalse(json.contains("<")); assertTrue(json.contains("\\u003c/script\\u003e"))
        assertTrue(json.contains("quote \\\" slash \\\\ line\\nnext\\ttab \\u2028 sep \\u0001 ctl"))
    }

    @Test fun tileLinesBecomeTilesAndAnythingElseIsSkipped() {
        val tiles = FrameApi.tiles("0.0000,0.0000,0.5000,1.0000,https://photos.google.com/a,b\nnot a tile\n0.5,0,1,1,http://insecure\n0.5000,0.0000,1.0000,1.0000,https://photos.google.com/c")
        assertEquals(listOf("https://photos.google.com/a,b", "https://photos.google.com/c"), tiles.map { it.url })
        assertEquals(0.5, tiles[0].right, 0.0)
    }

    @Test fun nonFiniteNumbersAndUnknownTypesAreHandled() {
        assertEquals("null", FrameApi.encode(Double.NaN)); assertEquals("[1,\"a\",null,true]", FrameApi.encode(listOf(1, "a", null, true)))
        assertEquals("{\"k\":1.5}", FrameApi.encode(mapOf("k" to 1.5)))
        try { FrameApi.encode(Any()); fail() } catch (_: IllegalArgumentException) { }
    }

    @Test fun savingOneSectionSendsOnlyThatSectionsFieldsAndMarker() {
        val fields = FrameApi.settingsFields("ambient", mapOf("ambient" to "on", "mixSettings" to "1", "recentPercent" to "0", "seconds" to "999", "action" to "next"))
        assertEquals(mapOf("ambient" to "on", "ambientSettings" to "1", "action" to "save"), fields)
    }

    @Test fun aToggleWithNoFieldMeansOffNotUnchanged() {
        assertEquals(mapOf("pairSettings" to "1", "action" to "save"), FrameApi.settingsFields("pair", emptyMap()))
    }

    @Test fun aPlaybackPostWithoutSecondsIsRefusedSoItCannotResetTheSeconds() {
        val message = badRequest { FrameApi.settingsFields("playback", mapOf("crop" to "on")) }
        assertTrue(message, message.contains("seconds"))
        assertEquals("30", FrameApi.settingsFields("playback", mapOf("seconds" to "30", "crop" to "on"))["seconds"])
    }

    @Test fun theSleepAndMixSectionsMustBeSentWhole() {
        assertTrue(badRequest { FrameApi.settingsFields("sleep", mapOf("sleepStart" to "22:00")) }.contains("sleepEnd"))
        val partial = mapOf("recentPercent" to "50", "memoryDays" to "14", "collageEvery" to "20")
        val message = badRequest { FrameApi.settingsFields("mix", partial) }
        listOf("recencyBias", "skipBlurry", "favoriteShare").forEach { assertTrue(it, message.contains(it)) }
        val whole = partial + mapOf("recencyBias" to "somewhat", "skipBlurry" to "off", "favoriteShare" to "some", "collages" to "on", "collageTheme_day" to "on", "junk" to "1")
        val sent = FrameApi.settingsFields("mix", whole)
        assertEquals("1", sent["mixSettings"]); assertEquals("on", sent["collageTheme_day"]); assertFalse(sent.containsKey("junk"))
    }

    @Test fun anUnknownSectionOrActionIsNotFoundAndTheSaveAndUploadActionsAreNotOnTheActionRoute() {
        assertEquals(404, FrameApi.handle("POST", "settings/everything", emptyMap(), { empty }, { ok() }).status)
        assertEquals(404, FrameApi.handle("POST", "action/save", mapOf("seconds" to "30"), { empty }, { fail("save must not run"); ok() }).status)
        assertEquals(404, FrameApi.handle("POST", "action/uploadApk", emptyMap(), { empty }, { fail("upload must not run"); ok() }).status)
        assertEquals(404, FrameApi.handle("GET", "nothing", emptyMap(), { empty }, { ok() }).status)
    }

    @Test fun anActionCarriesOnlyItsOwnParametersAndTheRightMethodIsRequired() {
        var seen: Map<String, String>? = null
        val reply = FrameApi.handle("POST", "action/sharedAlbum", mapOf("sharedLink" to "https://photos.app.goo.gl/x", "seconds" to "1", "mixSettings" to "1"), { empty }, { seen = it; ok("connected") })
        assertEquals(200, reply.status); assertEquals(mapOf("sharedLink" to "https://photos.app.goo.gl/x", "action" to "sharedAlbum"), seen)
        assertEquals("{\"ok\":true,\"message\":\"connected\"}", reply.json)
        assertEquals(405, FrameApi.handle("GET", "action/next", emptyMap(), { empty }, { ok() }).status)
        assertEquals(405, FrameApi.handle("GET", "settings/ambient", emptyMap(), { empty }, { ok() }).status)
        assertEquals(405, FrameApi.handle("POST", "state", emptyMap(), { empty }, { ok() }).status)
    }

    @Test fun aFailedSaveIsAnErrorWithTheReasonNotASuccess() {
        val reply = FrameApi.handle("POST", "settings/brightness", mapOf("brightness" to "500"), { empty }, { FrameApi.Outcome(false, "Choose 5 to 100 percent brightness.") })
        assertEquals(400, reply.status); assertEquals("{\"ok\":false,\"message\":\"Choose 5 to 100 percent brightness.\"}", reply.json)
        val missing = FrameApi.handle("POST", "settings/brightness", emptyMap(), { empty }, { fail("must not run without the field"); ok() })
        assertEquals(400, missing.status); assertTrue(missing.json.contains("\"ok\":false"))
    }

    @Test fun everySectionFieldAndMarkerIsOnThePageSoTheApiAndTheFormsAgree() {
        val page = FrameWeb.render(page0)
        FrameApi.sections.forEach { (name, spec) ->
            assertTrue("marker of $name", page.contains("name=\"${spec.marker}\" value=\"1\""))
            spec.fields.forEach { assertTrue("$name field $it", page.contains("name=\"$it\"")) }
            spec.prefixes.forEach { assertTrue("$name prefix $it", page.contains("name=\"$it")) }
        }
        CollageThemes.all.forEach { assertTrue(FrameApi.settingsFields("mix", mixBody() + ("collageTheme_${it.id}" to "on")).containsKey("collageTheme_${it.id}")) }
    }

    private fun mixBody() = mapOf("recentPercent" to "50", "memoryDays" to "14", "collageEvery" to "20", "recencyBias" to "even", "skipBlurry" to "off", "favoriteShare" to "off")

    private fun propertyNames(c: Class<*>) = c.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }

    @Test fun everyPropertyOfTheStateClassesIsAJsonNameSoTheNamesCannotDrift() {
        val json = FrameApi.stateJson(sample())
        listOf(FrameApi.Snapshot::class.java, FrameApi.Health::class.java, FrameApi.Album::class.java, FrameApi.Now::class.java, FrameApi.Tile::class.java,
            FrameApi.Favorites::class.java, FrameApi.FavoriteAlbum::class.java, FrameApi.Settings::class.java, FrameApi.Deck::class.java, FrameApi.PreloadEntry::class.java,
            FrameApi.Preload::class.java, FrameApi.Collages::class.java, FrameApi.Pairs::class.java, FrameApi.Device::class.java, FrameApi.Update::class.java)
            .forEach { c -> propertyNames(c).filter { it != "collageThemes" }.forEach { assertTrue("${c.simpleName}.$it", json.contains("\"$it\":")) } }
    }

    @Test fun storedValuesAreNamedByTheirPreferenceKeyAndThoseKeysAreReallyUsedByTheApp() {
        val source = java.io.File("src/main/java/com/framerevive/app/MainActivity.kt").readText()
        val names = listOf(FrameApi.Album::class.java, FrameApi.Now::class.java, FrameApi.FavoriteAlbum::class.java, FrameApi.Device::class.java, FrameApi.Update::class.java,
            FrameApi.Snapshot::class.java).flatMap { propertyNames(it) }.toSet()
        listOf("lastSuccessfulSync", "lastSyncAttempt", "lastCountCheck", "lastSyncError", "lastCountError", "lastPhotoError", "lastPhotoErrorAt", "observedCount",
            "playbackPaused", "lastGesture", "lastGestureAt", "lastPowerEvent", "nextWAKE", "updateResult", "previewNote", "lastFavoriteSync", "lastFavoriteCountCheck").forEach { key ->
            assertTrue("$key is a preference key in the app", source.contains("\"$key\""))
            assertTrue("$key is a name in the state", key in names)
        }
        listOf("collageTheme_day", "collageTheme_outing", "collageTheme_anniversary").forEach { assertTrue(it, FrameApi.stateJson(sample()).contains("\"$it\":")) }
    }

    @Test fun aSavedRefusalIsPassedOnButAnUnreadableNumberGetsTheGeneralMessage() {
        assertEquals("Choose 10 to 300 seconds per photo.", FrameApi.failureMessage(IllegalArgumentException("Choose 10 to 300 seconds per photo.")))
        assertEquals("Memory window required", FrameApi.failureMessage(IllegalStateException("Memory window required")))
        val general = "Could not save. Check the values and try again."
        assertEquals(general, FrameApi.failureMessage(NumberFormatException("For input string: \"abc\"")))
        assertEquals(general, FrameApi.failureMessage(IllegalArgumentException("Failed requirement.")))
        assertEquals(general, FrameApi.failureMessage(java.time.format.DateTimeParseException("Text '25:99' could not be parsed", "25:99", 0)))
    }

    @Test fun aStateThatCannotBeReadIsAJson500NotADroppedConnection() {
        val reply = FrameApi.handle("GET", "state", emptyMap(), { throw IllegalStateException("boom") }, { ok() })
        assertEquals(500, reply.status); assertTrue(reply.json.contains("\"ok\":false")); assertFalse(reply.json.contains("boom"))
    }

    @Test fun everySettingTheFormsSaveIsInTheStateUnderItsFormFieldName() {
        val settings = FrameApi.stateJson(sample()).substringAfter("\"settings\":{").substringBefore("}")
        FrameApi.sections.values.flatMap { it.fields }.forEach { assertTrue("$it", settings.contains("\"$it\":")) }
    }

    @Test fun theChangeLogShowsSettingsValuesAndActionParameterNamesButNeverLinksOrReads() {
        assertEquals("settings/playback crop=on seconds=90 -> 200", FrameApi.logLine("POST", "settings/playback", mapOf("seconds" to "90", "crop" to "on", "other" to "x"), 200, "{}"))
        assertEquals("settings/playback seconds=3 -> 400 (Choose 10 to 300 seconds per photo.)", FrameApi.logLine("POST", "settings/playback", mapOf("seconds" to "3"), 400, "{\"ok\":false,\"message\":\"Choose 10 to 300 seconds per photo.\"}"))
        val action = FrameApi.logLine("POST", "action/sharedAlbum", mapOf("sharedLink" to "https://photos.google.com/share/SECRET"), 200, "{}")!!
        assertEquals("action/sharedAlbum with sharedLink -> 200", action); assertFalse(action.contains("SECRET"))
        assertNull(FrameApi.logLine("GET", "state", emptyMap(), 200, "{}"))
    }
}
