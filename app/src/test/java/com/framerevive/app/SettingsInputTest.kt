package com.framerevive.app

import org.junit.Assert.*
import org.junit.Test

class SettingsInputTest {
    private fun refused(block: () -> Unit): String = try { block(); fail("expected a refusal"); "" } catch (e: IllegalArgumentException) { e.message.orEmpty() }

    @Test fun aNumberInRangeIsReadAndTheEdgesCount() {
        assertEquals(30, SettingsInput.int(mapOf("seconds" to "30"), "seconds", 10..300, "no"))
        assertEquals(10, SettingsInput.int(mapOf("seconds" to "10"), "seconds", 10..300, "no")); assertEquals(300, SettingsInput.int(mapOf("seconds" to "300"), "seconds", 10..300, "no"))
        assertEquals("spaces around a typed number do not matter", 45, SettingsInput.int(mapOf("seconds" to " 45 "), "seconds", 10..300, "no"))
    }

    @Test fun aMissingBlankNonNumericOrOutOfRangeValueIsRefusedWithTheMessageAndNeverReplacedByADefault() {
        for (bad in listOf(null, "", "  ", "abc", "3.5", "9", "301", "-1", "30 seconds")) {
            val fields = if (bad == null) emptyMap() else mapOf("seconds" to bad)
            assertEquals("Choose 10 to 300 seconds per photo.", refused { SettingsInput.int(fields, "seconds", 10..300, "Choose 10 to 300 seconds per photo.") })
        }
    }

    @Test fun aTimeOfDayIsReadAndAnythingElseIsRefused() {
        assertEquals(java.time.LocalTime.of(22, 0), SettingsInput.time(mapOf("t" to "22:00"), "t", "no")); assertEquals(java.time.LocalTime.of(7, 30), SettingsInput.time(mapOf("t" to " 07:30 "), "t", "no"))
        for (bad in listOf(null, "", "25:00", "7pm", "22.00")) {
            val fields = if (bad == null) emptyMap() else mapOf("t" to bad)
            assertEquals("Use a time like 22:00.", refused { SettingsInput.time(fields, "t", "Use a time like 22:00.") })
        }
    }
}
