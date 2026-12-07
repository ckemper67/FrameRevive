package com.framerevive.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumPoolTest {
    private fun photo(id: String, taken: Long, key: String = "", video: Boolean = false) = FramePhoto(id, "u-$id", taken, key = key, video = video)
    private fun album(title: String, vararg photos: FramePhoto) = Album(title, photos.toList())
    private fun ids(m: AlbumPool.Merged) = m.photos.map { it.id }

    @Test fun oneAlbumIsPlayedAsItIsWithNothingCopied() {
        val photos = listOf(photo("a", 1000, "ka"), photo("b", 1000, "kb"))
        val merged = AlbumPool.merge(listOf(Album("one", photos)))
        assertSame(photos, merged.photos)
        assertEquals(listOf(2), merged.kept); assertEquals(listOf(0), merged.hidden)
    }

    @Test fun noAlbumsGiveAnEmptyPool() {
        val merged = AlbumPool.merge(emptyList())
        assertTrue(merged.photos.isEmpty()); assertTrue(merged.kept.isEmpty())
    }

    @Test fun twoAlbumsArePlayedAsOnePoolInListOrderWithTheirSource() {
        val merged = AlbumPool.merge(listOf(album("one", photo("a", 1000, "ka")), album("two", photo("b", 2000, "kb"), photo("c", 3000, "kc"))))
        assertEquals(listOf("a", "b", "c"), ids(merged))
        assertEquals(listOf(0, 1, 1), merged.photos.map { it.source })
        assertEquals(listOf(1, 2), merged.kept); assertEquals(listOf(0, 0), merged.hidden)
    }

    @Test fun thePhotoInTwoAlbumsIsShownOnceAndTheEarlierAlbumKeepsIt() {
        val first = album("one", photo("a1", 1000, "same"), photo("a2", 2000, "ka2"))
        val second = album("two", photo("b1", 1000, "same"), photo("b2", 5000, "kb2"))
        val merged = AlbumPool.merge(listOf(first, second))
        assertEquals(listOf("a1", "a2", "b2"), ids(merged))
        assertEquals(listOf(2, 1), merged.kept); assertEquals(listOf(0, 1), merged.hidden)
        // Swapping the albums swaps who wins: the order of the list decides, not the order they were read in.
        assertEquals(listOf("b1", "b2", "a2"), ids(AlbumPool.merge(listOf(second, first))))
    }

    @Test fun aKeylessPhotoMatchesOnTheCaptureTimeOnlyWhenOneEarlierPhotoHasIt() {
        val first = album("one", photo("a1", 1000, "k1"), photo("burst1", 3000, "k2"), photo("burst2", 3000, "k3"))
        val second = album("two", photo("b-twin", 1000), photo("b-burst", 3000), photo("b-new", 9000), photo("b-undated", 0))
        assertEquals(listOf("a1", "burst1", "burst2", "b-burst", "b-new", "b-undated"), ids(AlbumPool.merge(listOf(first, second))))
    }

    @Test fun framesOfOneBurstInTheSameAlbumAreNotTakenForCopies() {
        val first = album("one", photo("a1", 5000, "k1"))
        val second = album("two", photo("b1", 3000), photo("b2", 3000))
        assertEquals(listOf("a1", "b1", "b2"), ids(AlbumPool.merge(listOf(first, second))))
    }

    @Test fun thePoolWorksFromTheEarlierAlbumsOnly() {
        // The third album's copy is matched against the first, even though the second did not hold it.
        val merged = AlbumPool.merge(listOf(album("one", photo("a", 1000, "k")), album("two", photo("b", 2000, "kb")), album("three", photo("c", 1000, "k"), photo("d", 4000, "kd"))))
        assertEquals(listOf("a", "b", "d"), ids(merged))
        assertEquals(listOf(0, 1, 2), merged.photos.map { it.source })
    }

    @Test fun anIdAlreadyInThePoolIsNotAddedAgain() {
        val merged = AlbumPool.merge(listOf(album("one", photo("x", 1000, "k1")), album("two", photo("x", 2000, "k2"))))
        assertEquals(listOf("x"), ids(merged))
    }

    @Test fun videosAreLeftOutOfEveryAlbum() {
        val merged = AlbumPool.merge(listOf(album("one", photo("a", 1000, "ka"), photo("v1", 2000, "kv1", video = true)), album("two", photo("b", 3000, "kb"), photo("v2", 4000, "kv2", video = true))))
        assertEquals(listOf("a", "b"), ids(merged))
        assertFalse(merged.photos.any { it.video })
    }

    @Test fun aVideoDoesNotHideTheStillThatSharesItsKey() {
        val merged = AlbumPool.merge(listOf(album("one", photo("v", 1000, "k", video = true)), album("two", photo("b", 1000, "k"))))
        assertEquals(listOf("b"), ids(merged))
    }
}
