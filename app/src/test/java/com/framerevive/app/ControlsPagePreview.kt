package com.framerevive.app

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Writes the controls page for the fixture state to the file named by FRAMEREVIVE_PAGE_PREVIEW, so the layout can be looked at in a
 * browser at phone width without the frame. Skips itself when the variable is not set.
 */
class ControlsPagePreview {
    @Test fun writesTheControlsPage() {
        val target = System.getenv("FRAMEREVIVE_PAGE_PREVIEW")
        assumeTrue("set FRAMEREVIVE_PAGE_PREVIEW to a file path to write the page", !target.isNullOrBlank())
        val state = StateFixture.sample(title = "Family photos", caption = "March 4, 2021")
            .let { it.copy(favorites = it.favorites.copy(count = 12, fromGoogle = 3, percent = 10, perDay = 2.4, returnDays = 5.0, shownToday = 3, shownLast7 = 11, shownTotal = 40,
                countingSinceEpochDay = 20_784L, distinctShown = 9), album = it.album.copy(lastCountCheck = it.timeMs - 90_000, lastSuccessfulSync = it.timeMs - 600_000),
                albums = listOf(FrameApi.AlbumRow("legacy", "Family photos", 15_500, 15_389, it.timeMs - 600_000, 1.0), FrameApi.AlbumRow("k3a9xz", "Frame", 43, 39, it.timeMs - 900_000, 8.0))) }
        val text = mapOf("bookmark" to "https://framerevive-07f78c36.local:8765/?key=0123456789abcdef0123456789abcdef", "hostnameStatus" to "Local hostname active.",
            "seconds" to "30", "brightness" to "55", "sleepStart" to "22:00", "sleepEnd" to "07:00", "recentPercent" to "50", "memoryPercent" to "50", "memoryDays" to "14",
            "collageEvery" to "20", "favoriteShare" to "some", "deckSummary" to "Deck: 3204 photos")
        File(target!!).writeText(FrameWeb.render(FrameWeb.State(text, setOf("shared", "crop", "date", "gestures", "blurBackground", "gentleTransitions", "ambient", "pairs", "collages", "preload")),
            FrameApi.stateJson(state)))
    }
}
