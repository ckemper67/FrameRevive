package com.framerevive.app

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumStoreTest {
    /** The shape of the `album.json` the frame wrote before there were several albums: no `itemCount`, no `weight`. */
    private fun legacyText() = JSONObject().put("albumId", "shared").put("title", "Family").put("sharedLink", "https://photos.app.goo.gl/x")
        .put("syncedAt", 1_700_000_000_000L).put("shareBase", "https://photos.google.com/share/AF1").put("shareKey", "key9")
        .put("photos", org.json.JSONArray()
            .put(JSONObject().put("id", "p1").put("url", "u1").put("takenMs", 1000).put("offsetMs", -3600000).put("discoveredMs", 0).put("w", 400).put("h", 300).put("k", "ka").put("a", 5))
            .put(JSONObject().put("id", "p2").put("url", "u2").put("takenMs", 2000).put("offsetMs", 0).put("discoveredMs", 0)))
        .toString()

    @Test fun theFileNamesAreStableAndTheLegacyAlbumKeepsItsOwn() {
        assertEquals("album.json", AlbumStore.fileName(AlbumStore.LEGACY))
        assertEquals("album-k3a9.json", AlbumStore.fileName("k3a9"))
        assertEquals(AlbumStore.LEGACY, AlbumStore.idOf("album.json"))
        assertEquals("k3a9", AlbumStore.idOf("album-k3a9.json"))
        assertNull(AlbumStore.idOf("favorites-album.json")); assertNull(AlbumStore.idOf("album-seed.json.tmp")); assertNull(AlbumStore.idOf("album-.json"))
    }

    @Test fun theSavedOrderWinsAndNothingFoundOnDiskIsDropped() {
        val files = setOf(AlbumStore.LEGACY, "b2", "a1", "c3")
        assertEquals(listOf(AlbumStore.LEGACY, "a1", "b2", "c3"), AlbumStore.order(files, null))
        assertEquals(listOf("c3", AlbumStore.LEGACY, "a1", "b2"), AlbumStore.order(files, listOf("c3", AlbumStore.LEGACY)))
        // An id in the order with no file is left out; a file the order does not mention follows the listed ones.
        assertEquals("a repeated id counts once", listOf("b2", "a1", AlbumStore.LEGACY, "c3"), AlbumStore.order(files, listOf("b2", "gone", "a1", "b2")))
        assertEquals(listOf("b2", "a1", AlbumStore.LEGACY, "c3"), AlbumStore.order(files, listOf("b2", "gone", "a1")))
        assertTrue(AlbumStore.order(emptySet(), listOf("x")).isEmpty())
    }

    @Test fun theOrderOfTheAlbumsIsKeptAcrossARestart() {
        val ids = listOf("k3a9xz", AlbumStore.LEGACY, "b2c4dd")
        val saved = AlbumStore.parseOrder(AlbumStore.orderText(ids))
        assertEquals(ids, saved)
        // The ids are random, so by name alone the added albums would come in another order than they were added in.
        assertEquals(ids, AlbumStore.order(ids.toSet(), saved))
        assertEquals(listOf(AlbumStore.LEGACY, "b2c4dd", "k3a9xz"), AlbumStore.order(ids.toSet(), null))
        assertEquals(emptyList<String>(), AlbumStore.parseOrder("\n \n"))
    }

    @Test fun theFileTheFrameHasNowIsReadWithNoNewSizeAndNothingToRead() {
        val album = AlbumStore.parse(legacyText(), AlbumStore.LEGACY, recordedCount = 15_500)
        assertEquals("https://photos.app.goo.gl/x", album.link); assertEquals("Family", album.title); assertEquals("shared", album.sourceId)
        assertEquals(2, album.photos.size); assertEquals(ShareLink("https://photos.google.com/share/AF1", "key9"), album.share)
        assertEquals("the size the old build kept, so the first check sees no change", 15_500, album.itemCount)
        assertEquals(1.0, album.weight, 0.0)
        assertEquals("a file with no size and no recorded size falls back to its photo count", 2, AlbumStore.parse(legacyText(), AlbumStore.LEGACY).itemCount)
    }

    @Test fun aSizeInTheFileWinsOverTheOldRecordedOne() {
        val text = JSONObject(legacyText()).put("itemCount", 15_620).toString()
        assertEquals(15_620, AlbumStore.parse(text, AlbumStore.LEGACY, recordedCount = 15_500).itemCount)
        assertEquals("0 is a real size (an empty album), not a missing one", 0, AlbumStore.parse(JSONObject(legacyText()).put("itemCount", 0).toString(), "x", 99).itemCount)
    }

    @Test fun whatIsWrittenReadsBackAndStillHasTheFieldsAnOlderBuildNeeds() {
        val album = AlbumStore.parse(legacyText(), AlbumStore.LEGACY, 15_500).let { it.copy(photos = it.photos.map { p -> p.copy(discoveredMs = 77) }, itemCount = 15_501, weight = 3.0) }
        val written = AlbumStore.toJson(album)
        for (field in listOf("albumId", "photos", "title", "sharedLink", "syncedAt")) assertTrue("$field is kept for an older build", written.has(field))
        val back = AlbumStore.parse(written.toString(), AlbumStore.LEGACY)
        assertEquals(album, back)
        assertEquals(77L, back.photos[0].discoveredMs)
    }

    @Test fun everyReadableFileIsLoadedInOrderAndABadOneIsSkippedNotDeleted() {
        val dir = File(System.getProperty("java.io.tmpdir"), "albumstore-" + System.nanoTime()).apply { mkdirs() }
        try {
            File(dir, "album.json").writeText(legacyText())
            File(dir, "album-b2.json").writeText(AlbumStore.toJson(AlbumStore.parse(legacyText(), "b2", 1).copy(title = "Trip")).toString())
            File(dir, "album-bad.json").writeText("not json")
            File(dir, "favorites-album.json").writeText(legacyText())
            val loaded = AlbumStore.loadAll(dir, listOf("b2")) { if (it == AlbumStore.LEGACY) 15_500 else null }
            assertEquals(listOf("b2", AlbumStore.LEGACY), loaded.map { it.id })
            assertEquals(listOf("Trip", "Family"), loaded.map { it.title })
            assertEquals(15_500, loaded[1].itemCount)
            assertTrue(File(dir, "album-bad.json").exists())
        } finally { dir.deleteRecursively() }
    }

    /** The album file pulled from a frame with adb (see docs/albums-plan.md); skipped when there is none. */
    @Test fun theCatalogPulledFromTheFrameReadsAsTheLegacyAlbumAndWritesBackTheSamePhotos() {
        val file = listOf("../local/frame-album/album.json", "local/frame-album/album.json").map(::File).firstOrNull { it.isFile }
        org.junit.Assume.assumeTrue("no catalog pulled from the frame", file != null)
        val text = file!!.readText()
        val rows = JSONObject(text).getJSONArray("photos").length()
        val album = AlbumStore.parse(text, AlbumStore.LEGACY, recordedCount = rows)
        assertEquals(rows, album.photos.size); assertEquals("the size the old build recorded, so nothing is read again", rows, album.itemCount)
        assertTrue(album.link.isNotBlank()); assertTrue(album.share != null)
        val again = AlbumStore.parse(AlbumStore.toJson(album).toString(), AlbumStore.LEGACY)
        assertEquals(album.photos, again.photos); assertEquals(album.copy(), again)
    }
}
