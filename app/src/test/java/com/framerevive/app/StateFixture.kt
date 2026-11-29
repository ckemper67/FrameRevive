package com.framerevive.app

/** A typical frame state for tests of the JSON interface and of the page's wording. */
object StateFixture {
    const val TILE_URL = "https://photos.google.com/share/AF1QipFixtureAlbum/photo/AF1QipFixturePhoto?key=FixtureShareKey"
    fun sample(title: String = "Family", caption: String = "March 4, 2021") = FrameApi.Snapshot(
        version = "0.5.26-alpha", timeMs = 1_795_969_000_000, zoneId = "America/Los_Angeles", zoneOffsetSeconds = -28_800,
        health = FrameApi.Health(needsSetup = false, legacySession = false, shared = true, syncing = false, busy = false, setupMessage = null),
        album = FrameApi.Album(title, "https://photos.app.goo.gl/FixtureAlbum", 3204, 2, null, null, null, null, null, null, null, null),
        now = FrameApi.Now(7, caption, false, false, false, false, false, false, listOf(FrameApi.Tile(0.0, 0.0, 1.0, 1.0, TILE_URL))),
        favorites = FrameApi.Favorites(0, 0, 0, null, null, 0, 0, 0, null, 0, 0, 0, FrameApi.FavoriteAlbum("Frame favorites", 12, 10, 1, 1, null, 1L, 2L)),
        settings = FrameApi.Settings(30, 55, true, true, true, true, true, "picture", true, false, "22:00", "07:00", true, "pause", "off", "off", 50, 14,
            "somewhat", "off", "some", true, 20, mapOf("collageTheme_day" to true, "collageTheme_outing" to false, "collageTheme_anniversary" to true), true),
        deck = FrameApi.Deck(3204, 100, 3, 3104, 12), preload = FrameApi.Preload("active", listOf(FrameApi.PreloadEntry(1L, "ready"))),
        collages = FrameApi.Collages(0, 0, null, emptyList(), 0, 0, 0), pairs = FrameApi.Pairs("portrait", 30),
        device = FrameApi.Device(true, false, null, null, null, null), update = FrameApi.Update("Choose a file.", false, false, null),
        previewNote = null)
}
