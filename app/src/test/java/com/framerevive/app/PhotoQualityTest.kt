package com.framerevive.app

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PhotoQualityTest {
    private val width=341
    private val height=256

    /** Sharp rectangles: plenty of hard edges, like a normal photo of objects. */
    private fun rectangles(seed:Int):IntArray {
        val random=Random(seed); val luma=IntArray(width*height) { 200 }
        repeat(40) {
            val x0=random.nextInt(width-40); val y0=random.nextInt(height-40)
            val w=20+random.nextInt(100); val h=20+random.nextInt(100); val value=20+random.nextInt(215)
            for (y in y0 until minOf(height,y0+h)) for (x in x0 until minOf(width,x0+w)) luma[y*width+x]=value
        }
        return luma
    }
    private fun blur(luma:IntArray,radius:Int):IntArray {
        val out=IntArray(luma.size); 
        for (y in 0 until height) for (x in 0 until width) {
            var sum=0; var count=0
            for (yy in maxOf(0,y-radius)..minOf(height-1,y+radius)) for (xx in maxOf(0,x-radius)..minOf(width-1,x+radius)) { sum+=luma[yy*width+xx]; count++ }
            out[y*width+x]=sum/count
        }
        return out
    }
    private fun score(luma:IntArray)=PhotoQuality.measure(luma,width,height)

    @Test fun blurLowersTheFocusMeasureByAnOrderOfMagnitude() {
        val sharp=score(rectangles(1)); val soft=score(blur(rectangles(1),3))
        assertTrue(sharp.visible); assertTrue(soft.visible)
        assertTrue(sharp.sharpness > soft.sharpness*8f)
        assertTrue(soft.sharpness < 0.004f)
    }
    @Test fun smoothRampsAndFlatFieldsAreNotSharp() {
        val ramp=IntArray(width*height) { i -> (i % width) * 255 / (width-1) }
        assertEquals(0f,score(ramp).sharpness,0.0001f)
        assertEquals(0f,score(IntArray(width*height) { 128 }).contrast,0.0001f)
        assertFalse(score(IntArray(width*height) { 128 }).visible)
    }
    @Test fun exposureAndClippingRejectUnusableFrames() {
        assertFalse(score(IntArray(width*height) { 5 }).visible)
        assertFalse(score(IntArray(width*height) { 252 }).visible)
        // A dark night shot still has structure to measure: dark base, brighter sky, light sources.
        val night=IntArray(width*height) { i -> (10+(i%width)/4+Random(i).nextInt(6)).coerceAtMost(255) }
        assertTrue(score(night).visible)
        // Mostly blown highlights leave nothing to show.
        val blown=IntArray(width*height) { if(it%10<7) 255 else 200 }
        assertFalse(score(blown).visible)
    }
    @Test fun storedScoresRejectOnlyPlainlyUnusablePhotos() {
        val flat=score(IntArray(width*height) { 128 })
        assertEquals(PhotoQuality.REJECTED,PhotoQuality.stored(flat),0f)
        val sharp=score(rectangles(2))
        assertEquals(sharp.sharpness,PhotoQuality.stored(sharp),0.0001f)
    }
    @Test fun aSoftPhotoIsDroppedAgainstTheAlbumsOwnMedian() {
        val sharpScores=(1..40).map { score(rectangles(it)).sharpness }
        val median=PhotoQuality.median(sharpScores)!!
        val soft=PhotoQuality.stored(score(blur(rectangles(99),3)))
        assertFalse(PhotoQuality.acceptable(soft,median))
        assertTrue(PhotoQuality.acceptable(sharpScores[0],median))
        assertTrue(soft<median*PhotoQuality.SOFT_FRACTION)
    }
    @Test fun withoutEnoughSamplesOrAFilterableAlbumNothingIsDropped() {
        assertNull(PhotoQuality.median(listOf(0.1f,0.2f)))
        assertNull(PhotoQuality.median(emptyList()))
        assertTrue(PhotoQuality.acceptable(0.0001f,null))
        assertTrue(PhotoQuality.acceptable(0f,0.0001f))
        assertTrue(PhotoQuality.acceptable(null,0.5f))
        assertFalse(PhotoQuality.acceptable(PhotoQuality.REJECTED,0.5f))
    }
    @Test fun theMedianIgnoresRejectionsAndSortsScores() {
        val scores=List(30) { 0.01f*(it+1) }+List(5) { PhotoQuality.REJECTED }
        assertEquals(0.16f,PhotoQuality.median(scores)!!,0.0001f)
        assertEquals(0.01f,PhotoQuality.median(List(30) { 0.01f })!!,0.0001f)
    }

    @Test fun theStrictnessPresetsSetTheShareOfTypicalSharpnessKept() {
        val median = 0.03f
        assertTrue(PhotoQuality.acceptable(0.01f, median, Sharpness.LIGHT.fraction))
        assertFalse("a quarter of typical is kept by light but not by medium", PhotoQuality.acceptable(0.006f, median, Sharpness.MEDIUM.fraction))
        assertTrue(PhotoQuality.acceptable(0.006f, median, Sharpness.LIGHT.fraction))
        assertFalse(PhotoQuality.acceptable(0.010f, median, Sharpness.STRONG.fraction))
        assertTrue(PhotoQuality.acceptable(0.010f, median, Sharpness.MEDIUM.fraction))
    }

    @Test fun offStillRefusesUnusableExposureButNotBlur() {
        assertTrue(PhotoQuality.acceptable(0.0001f, 0.03f, Sharpness.OFF.fraction))
        assertFalse(PhotoQuality.acceptable(PhotoQuality.REJECTED, 0.03f, Sharpness.OFF.fraction))
        assertTrue("unscored photos always pass", PhotoQuality.acceptable(null, 0.03f, Sharpness.STRONG.fraction))
    }

    @Test fun aPhotoIsRelatedToTheAlbumsTypicalSharpness() {
        assertEquals(0.5f, PhotoQuality.relative(0.015f, 0.03f)!!, 1e-6f)
        assertEquals(null, PhotoQuality.relative(null, 0.03f))
        assertEquals(null, PhotoQuality.relative(PhotoQuality.REJECTED, 0.03f))
        assertEquals(null, PhotoQuality.relative(0.01f, null))
    }

    @Test fun scoresAreCountedIntoBandsOfTypicalSharpness() {
        val scores = listOf(0.001f, 0.002f, 0.006f, 0.010f, 0.015f, 0.040f, PhotoQuality.REJECTED)
        assertEquals(listOf(2, 1, 1, 1, 1), PhotoQuality.bands(scores, 0.03f))
        assertEquals(null, PhotoQuality.bands(scores, null))
    }

    @Test fun settingsComeFromStoredIdsAndDefaultToTwentyFivePercent() {
        assertEquals(Sharpness.MEDIUM, Sharpness.of(null))
        assertEquals(Sharpness.MEDIUM, Sharpness.of("nonsense"))
        assertEquals(Sharpness.STRONG, Sharpness.of("strong"))
        assertEquals(Sharpness.LIGHT, Sharpness.of("light"))
        assertEquals(0.25f, Sharpness.DEFAULT.fraction!!, 0f)
        assertEquals("the original collage rule stays available", PhotoQuality.SOFT_FRACTION, Sharpness.LIGHT.fraction)
    }
    @Test fun theBrightnessSpreadTellsAMuddyDarkPhotoFromANightSkylineWithTheSameMean() {
        val muddy = IntArray(width * height) { 30 + (it % 7) }
        val skyline = IntArray(width * height) { if (it % 10 == 0) 230 else 10 }
        val a = score(muddy); val b = score(skyline)
        assertTrue("both are dark on average: ${a.mean} ${b.mean}", a.mean < 45 && b.mean < 45)
        assertTrue("the muddy one has nothing bright: p95 ${a.p95}", a.p95 < 100); assertTrue("the skyline has lights: p95 ${b.p95}", b.p95 > 180)
        assertTrue(b.shadow > 0.85f); assertEquals(0f, a.highlight, 0f)
        assertEquals(PhotoQuality.DETAIL_COUNT, b.details().size)
    }

    @Test fun theHighlightShareCountsOnlyVeryBrightPixels() {
        val half = IntArray(width * height) { if (it % 2 == 0) 250 else 100 }
        assertEquals(0.5f, score(half).highlight, 0.01f); assertEquals(0f, score(half).shadow, 0f)
    }
    @Test fun aFlatScreenshotLooksUnlikeAPhotoByItsDominantLevelsAndFewColors() {
        val shot = IntArray(width * height) { if (it % 13 == 0) 40 else 250 }
        val rgbShot = IntArray(width * height) { if (it % 13 == 0) 0x282828 else 0xfafafa }
        val photo = rectangles(3); val rgbPhoto = IntArray(photo.size) { (photo[it] shl 16) or (photo[(it * 7) % photo.size] shl 8) or photo[(it * 13) % photo.size] }
        val a = PhotoQuality.measure(shot, width, height, rgbShot); val b = PhotoQuality.measure(photo, width, height, rgbPhoto)
        assertTrue("screenshot top3 ${a.top3}", a.top3 > 0.95f); assertTrue("photo top3 ${b.top3}", b.top3 < a.top3)
        assertTrue("screenshot colors ${a.colors}", a.colors <= 2); assertTrue("photo colors ${b.colors}", b.colors > a.colors)
        assertEquals("grey has no colorfulness", 0f, a.colorfulness, 0.01f)
    }

    @Test fun colorfulnessSeparatesVividFromGreyAndIsZeroWithoutColorData() {
        val grey = IntArray(width * height) { 0x808080 }
        val vivid = IntArray(width * height) { if (it % 2 == 0) 0xff0000 else 0x0000ff }
        val luma = IntArray(width * height) { 100 }
        assertEquals(0f, PhotoQuality.measure(luma, width, height, grey).colorfulness, 0.01f)
        assertTrue(PhotoQuality.measure(luma, width, height, vivid).colorfulness > 100f)
        assertEquals(0f, PhotoQuality.measure(luma, width, height).colorfulness, 0f)
        assertEquals(PhotoQuality.DETAIL_COUNT, score(luma).details().size)
    }

    @Test fun theCenterIsJudgedOnItsOwnSoASoftSubjectInASharpSettingIsCaught() {
        val softCenter = IntArray(width * height) { i -> val x = i % width; val y = i / width
            if (x in width / 4 until width * 3 / 4 && y in height / 4 until height * 3 / 4) 60 + (x + y) / 8 else if ((x + y) % 2 == 0) 20 else 230 }
        val s = score(softCenter)
        assertTrue("center ${s.centerSharpness} vs whole ${s.sharpness}", s.centerSharpness < s.sharpness / 4)
    }
}
