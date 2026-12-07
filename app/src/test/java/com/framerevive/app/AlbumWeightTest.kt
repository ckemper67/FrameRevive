package com.framerevive.app

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumWeightTest {
    private fun photo(id: String, source: Int, taken: Long = 1_000_000L) = FramePhoto(id, "u", taken, source = source)
    /** Both albums spread over the same dates, newest first, so neither sits outside the newest window the deck draws from when it has no weights. */
    private fun pool(a: Int, b: Int) = ((0 until a).map { photo("a$it", 0, 1_000_000L - it * 2_000L / a * 1000) } + (0 until b).map { photo("b$it", 1, 1_000_000L - it * 2_000L / b * 1000 - 500) })
        .sortedByDescending { it.takenMs }

    @Test fun equalWeightsAreInactiveAndLeaveTheDeckExactlyAsItWas() {
        assertFalse(AlbumWeights(listOf(1.0, 1.0), 0).active)
        assertFalse(AlbumWeights(listOf(3.0, 3.0), 0).active)
        assertTrue(AlbumWeights(listOf(1.0, 2.0), 0).active)
        val photos = pool(300, 300)
        val seen = photos.take(250).associate { it.id to PlayRecord(100L + it.id.hashCode().mod(50), 1) }
        for (history in listOf(emptyMap(), seen)) {
            val plain = PhotoDeck.deck(photos, history, 100, Random(5))
            val weighted = PhotoDeck.deck(photos, history, 100, Random(5), albums = AlbumWeights(listOf(3.0, 3.0), 1_000))
            assertEquals(plain.map { it.id }, weighted.map { it.id })
        }
    }

    @Test fun aHeavierAlbumIsDrawnMoreOftenAmongPhotosNeverShown() {
        val photos = pool(1000, 1000)
        val drawn = PhotoDeck.deck(photos, emptyMap(), 200, Random(9), albums = AlbumWeights(listOf(1.0, 4.0), 0))
        val heavy = drawn.count { it.source == 1 }
        // Weights 1 and 4 over equal numbers should give the heavy album four photos in five.
        assertTrue("heavy album got $heavy of 200", heavy in 140..180)
        val equal = PhotoDeck.deck(photos, emptyMap(), 200, Random(9), albums = AlbumWeights(listOf(1.0, 1.0), 0)).count { it.source == 1 }
        assertTrue("without weights it got $equal of 200", equal in 60..140)
    }

    @Test fun aShownPhotoOfAHeavierAlbumIsDueSoonerByItsAgeTimesItsWeight() {
        val light = photo("light", 0); val heavy = photo("heavy", 1)
        val weights = AlbumWeights(listOf(1.0, 4.0), now = 100)
        // The light photo was shown 100 ago; a heavy one is due as soon as 25 ago (25 x 4 = 100).
        fun first(heavyShownAt: Long) = PhotoDeck.deck(listOf(light, heavy), mapOf("light" to PlayRecord(0, 1), "heavy" to PlayRecord(heavyShownAt, 1)), 1, albums = weights).single().id
        assertEquals("heavy", first(70))
        assertEquals("light", first(80))
        // Without the weights, the photo shown longest ago always wins.
        assertEquals("light", PhotoDeck.deck(listOf(light, heavy), mapOf("light" to PlayRecord(0, 1), "heavy" to PlayRecord(70, 1)), 1).single().id)
    }

    @Test fun weightsReachThePlaylistThroughTheEngine() {
        val photos = pool(2000, 200)
        val today = java.time.LocalDate.of(2026, 12, 7)
        val settings = CycleSettings(roundSize = 300, recentPercent = 100)
        fun share(albums: AlbumWeights?): Int {
            val built = PlaybackEngine.buildCycle(photos, today, settings, emptyMap(), photos, null, emptyMap(), { null }, emptySet(), Random(2), albums = albums)
            return built.playlist.count { it.source == 1 }
        }
        val plain = share(null)
        val heavy = share(AlbumWeights(listOf(1.0, 8.0), 0))
        assertTrue("$plain without weights, $heavy with a weight of 8", heavy > plain * 3)
    }
}
