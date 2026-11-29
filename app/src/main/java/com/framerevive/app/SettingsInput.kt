package com.framerevive.app

import java.time.LocalTime
import java.time.format.DateTimeParseException

/**
 * Reads a saved settings field strictly. A value that is missing, not a number, or out of range is refused with the message the owner sees, never replaced by
 * a default: saving a typo must not quietly change a setting.
 */
object SettingsInput {
    fun int(fields: Map<String, String>, key: String, range: IntRange, message: String): Int {
        val value = fields[key]?.trim()?.toIntOrNull()
        require(value != null && value in range) { message }
        return value!!
    }

    /** A time of day such as 22:00 or 07:30. */
    fun time(fields: Map<String, String>, key: String, message: String): LocalTime =
        try { LocalTime.parse(fields[key]?.trim().orEmpty()) } catch (_: DateTimeParseException) { throw IllegalArgumentException(message) }
}
