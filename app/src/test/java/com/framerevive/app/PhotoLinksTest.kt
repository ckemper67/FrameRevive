package com.framerevive.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoLinksTest {
    @Test fun aPhotoOpensByItsLibraryAddressWithNoAlbumKey() {
        assertEquals("https://photos.google.com/photo/AF1QipPhoto-1_x", PhotoLinks.url("AF1QipPhoto-1_x"))
        assertFalse("no key travels in the address", PhotoLinks.url("p")!!.contains("key"))
    }

    @Test fun nothingIsBuiltForAnIdThatCouldChangeTheAddress() {
        assertNull(PhotoLinks.url("p/../../x?y=1")); assertNull(PhotoLinks.url("")); assertNull(PhotoLinks.url("a b")); assertNull(PhotoLinks.url("p#frag"))
    }

    @Test fun theTilesOfACollageBecomeSharesOfThePictureAndOneLineEach() {
        val photos = listOf(FramePhoto("a", "u", 1), FramePhoto("b", "u", 1))
        val panels = listOf(CollageLayout.Panel(1, CollageLayout.Box(0f, 0f, 100f, 200f)), CollageLayout.Panel(0, CollageLayout.Box(100f, 0f, 400f, 200f)))
        val tiles = PhotoLinks.tiles(panels, photos, 400, 200)
        assertEquals(listOf("b" to 0.25f, "a" to 1.0f), tiles.map { it.id to it.right })
        val text = PhotoLinks.lines(tiles) { "https://photos.google.com/x/$it" }
        assertEquals(listOf("0.0000,0.0000,0.2500,1.0000,https://photos.google.com/x/b", "0.2500,0.0000,1.0000,1.0000,https://photos.google.com/x/a"), text.lines())
    }

    @Test fun aTileWithoutAnAddressIsLeftOutAndAWholePictureCoversEverything() {
        assertEquals("", PhotoLinks.lines(PhotoLinks.whole("a")) { null })
        assertTrue(PhotoLinks.lines(PhotoLinks.whole("a")) { "u" }.startsWith("0.0000,0.0000,1.0000,1.0000,u"))
    }
}
