package com.framerevive.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameDiagnosticsLogTest {
    @Test fun theRecentLogKeepsTheNewestFewLinesNewestFirst() {
        var log: String? = null
        for (i in 1..5) log = FrameDiagnostics.recent(log, "line $i")
        assertEquals("line 5\nline 4\nline 3", log)
        assertEquals("a b", FrameDiagnostics.recent(null, "a\nb"))
    }
}
