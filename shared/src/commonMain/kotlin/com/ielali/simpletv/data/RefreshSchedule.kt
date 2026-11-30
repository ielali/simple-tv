package com.ielali.simpletv.data

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * When the daily catalog refresh runs. The TV may be off at the set time, so the rule is "the most
 * recent scheduled moment has not been run yet", which also catches up after the TV was switched off.
 */
object RefreshSchedule {
    const val DEFAULT_TIME = "04:00"
    private val pattern = Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""")

    /** "21:00" style; anything else falls back to the default. */
    fun normalise(time: String?): String {
        val m = time?.trim()?.let(pattern::find) ?: return DEFAULT_TIME
        return Portable.twoDigits(m.groupValues[1].toInt()) + ":" + Portable.twoDigits(m.groupValues[2].toInt())
    }

    /** [time] on [date] in [zone]; a time skipped by a clock change moves forward by the gap, as java.time did. */
    private fun at(date: LocalDate, time: String, zone: TimeZone): Instant {
        val (h, m) = normalise(time).split(':').map { it.toInt() }
        return LocalDateTime(date, LocalTime(h, m)).toInstant(zone)
    }

    /** The latest scheduled moment at or before [nowMs]. */
    fun lastDue(nowMs: Long, time: String, zone: TimeZone): Long {
        val now = Instant.fromEpochMilliseconds(nowMs)
        val date = now.toLocalDateTime(zone).date
        val today = at(date, time, zone)
        return (if (today <= now) today else at(date.minus(1, DateTimeUnit.DAY), time, zone)).toEpochMilliseconds()
    }

    /** The next scheduled moment after [nowMs]. */
    fun nextDue(nowMs: Long, time: String, zone: TimeZone): Long {
        val now = Instant.fromEpochMilliseconds(nowMs)
        val date = now.toLocalDateTime(zone).date
        val today = at(date, time, zone)
        return (if (today > now) today else at(date.plus(1, DateTimeUnit.DAY), time, zone)).toEpochMilliseconds()
    }

    /** True when a scheduled moment has passed since the last automatic run (or there never was one). */
    fun isDue(nowMs: Long, lastAutoRunMs: Long, time: String, zone: TimeZone): Boolean =
        lastAutoRunMs < lastDue(nowMs, time, zone)
}
