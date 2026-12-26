package com.alldeploy.gymtracker.core

import java.math.BigDecimal
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Reading and showing weights. Weights have no unit. */
object Weights {
    const val MAX = 9999.0

    /**
     * The weight typed in [text], or null when it is not one. Accepts the digits of any script,
     * "," and the Arabic decimal separator as the decimal point, at most 2 decimal places, from
     * 0 to [MAX].
     */
    fun parse(text: String): Double? {
        val cleaned = text.trim().map { c ->
            if (c == ',' || c == '\u066B') '.' else c.digitToIntOrNull()?.let { '0' + it } ?: c
        }.joinToString("")
        if (!Regex("""[0-9]{1,4}(\.[0-9]{0,2})?""").matches(cleaned)) return null
        val value = cleaned.toDoubleOrNull() ?: return null
        return if (value in 0.0..MAX) value else null
    }

    /** "60", "61.3", "26.25": no trailing zeros, at most 2 decimal places. */
    fun format(w: Double): String {
        val rounded = BigDecimal.valueOf(w).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros()
        return if (rounded.signum() == 0) "0" else rounded.toPlainString()
    }
}

/** How times are put into words on the main screen. */
object TimeWords {
    // Days and times are shown in each log's own offset: what the clock showed when it was logged.
    // So they stay the same after a clock change, and the list and the history agree.
    private val locale = Locale.UK
    private val hhmm = DateTimeFormatter.ofPattern("HH:mm", locale)
    private val dayMonth = DateTimeFormatter.ofPattern("d MMM", locale)
    private val weekdayDayMonth = DateTimeFormatter.ofPattern("EEE d MMM", locale)
    private val weekdayDayMonthYear = DateTimeFormatter.ofPattern("EEE d MMM yyyy", locale)
    private val dayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
    private val month = DateTimeFormatter.ofPattern("MMMM", locale)
    private val monthYear = DateTimeFormatter.ofPattern("MMMM yyyy", locale)

    /** "just now", "25 min ago", "1 hour ago", "yesterday", "4 days ago", "on 14 Nov", "on 14 Nov 2025". A time still to come is a day too. */
    fun relative(then: OffsetDateTime, now: OffsetDateTime): String {
        val gap = Duration.between(then, now)
        val days = ChronoUnit.DAYS.between(then.toLocalDate(), now.toLocalDate())
        return when {
            // The clock was wrong then, or is now. A little is no more than a corrected clock.
            gap.toHours() < 0 -> "on " + day(then, now)
            gap.seconds < 60 -> "just now"
            gap.toMinutes() < 60 -> "${gap.toMinutes()} min ago"
            gap.toHours() < 24 -> if (gap.toHours() == 1L) "1 hour ago" else "${gap.toHours()} hours ago"
            days <= 1 -> "yesterday"
            days < 7 -> "$days days ago"
            else -> "on " + day(then, now)
        }
    }

    /** "18:04 on Wed 2 Dec", with the year when it is not [now]'s. */
    fun exact(then: OffsetDateTime, now: OffsetDateTime): String =
        then.format(hhmm) + " on " + then.format(if (then.year == now.year) weekdayDayMonth else weekdayDayMonthYear)

    // Visits and the calendar read logs the same way, so a log never lands on two different days.

    /** A day for a line of history: "12 Nov", with the year when it is not [now]'s ("12 Nov 2025"). */
    fun day(then: OffsetDateTime, now: OffsetDateTime): String =
        then.format(if (then.year == now.year) dayMonth else dayMonthYear)

    /** A day with its year, always: "3 Mar 2025". */
    fun date(then: OffsetDateTime): String = then.format(dayMonthYear)

    /** When a log was made, for the history: "27 Nov, 18:10". */
    fun logWhen(then: OffsetDateTime, now: OffsetDateTime): String =
        day(then, now) + ", " + then.format(hhmm)

    /** The heading over a month of history: "NOVEMBER", with the year when it is not [now]'s. */
    fun monthHeading(then: OffsetDateTime, now: OffsetDateTime): String =
        then.format(if (then.year == now.year) month else monthYear).uppercase(locale)
}
