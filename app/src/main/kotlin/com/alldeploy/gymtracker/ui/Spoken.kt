package com.alldeploy.gymtracker.ui

import com.alldeploy.gymtracker.core.ChartPoint
import com.alldeploy.gymtracker.core.Day
import com.alldeploy.gymtracker.core.Row
import com.alldeploy.gymtracker.core.TimeWords
import com.alldeploy.gymtracker.core.Weights
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// What a screen reader says where the screen itself relies on place, colour or a drawing.

/** "Squat, last 90, best 95, changed this visit". */
internal fun rowWords(row: Row, hasLogs: Boolean = true): String {
    if (!hasLogs) return "${row.name}, no logs yet"
    val changed = row.nameGold || row.lastGold || row.bestGold
    return "${row.name}, last ${Weights.format(row.last)}, best ${Weights.format(row.best)}" +
        if (changed) ", changed this visit" else ""
}

/** The change of an exercise over the chosen period, as the Stats page's list shows it: "up 5", "no change". */
internal fun changeWords(change: Double?): String {
    val amount = change?.let { Weights.format(it) }
    return when {
        amount == null -> "no change to show"
        amount == "0" -> "no change"
        amount.startsWith("-") -> "down " + amount.removePrefix("-")
        else -> "up $amount"
    }
}

/**
 * The chart in words: "Chart: 3 visits. From 60 on 1 Dec to 70 on 20 Dec. Lowest 60, highest 72.5."
 * As in the chart, a first point exactly at [start] was carried in from before and is not a visit.
 */
internal fun chartWords(points: List<ChartPoint>, start: OffsetDateTime?, now: OffsetDateTime): String {
    if (points.isEmpty()) return "Chart: no logs in this period"
    val first = points.first()
    val last = points.last()
    val visits = points.size - if (first.at == start) 1 else 0
    fun words(p: ChartPoint) = Weights.format(p.weight) + " on " + TimeWords.day(p.at, now)
    return when {
        visits == 0 -> "Chart: no visits in this period. The weight stayed at ${Weights.format(first.weight)}."
        points.size == 1 -> "Chart: 1 visit. ${words(first)}."
        else -> "Chart: " + (if (visits == 1) "1 visit" else "$visits visits") + ". From ${words(first)} to ${words(last)}. " +
            "Lowest ${Weights.format(points.minOf { it.weight })}, highest ${Weights.format(points.maxOf { it.weight })}."
    }
}

private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.UK)
private val dayMonth = DateTimeFormatter.ofPattern("d MMMM", Locale.UK)

/** The calendar in words, newest week first: "Visits in the last 6 weeks. This week: Monday, Friday. Last week: none. ..." */
internal fun calendarWords(weeks: List<List<Day>>): String =
    "Visits in the last ${weeks.size} weeks. " + weeks.reversed().mapIndexed { back, week ->
        val name = when (back) {
            0 -> "This week"
            1 -> "Last week"
            else -> "Week of " + week.first().date.format(dayMonth)
        }
        name + ": " + week.filter { it.visited }.joinToString { it.date.format(weekday) }.ifEmpty { "none" } + "."
    }.joinToString(" ")
