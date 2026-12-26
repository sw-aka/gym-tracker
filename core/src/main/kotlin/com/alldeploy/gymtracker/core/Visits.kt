package com.alldeploy.gymtracker.core

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** A log with its time read. */
data class TimedEntry(val entry: EntryRec, val at: OffsetDateTime)

/**
 * A visit to the gym: a run of logs, oldest first, each less than the gap after the one before.
 * Nothing starts or ends a visit by hand; visits are worked out from the times of the logs.
 */
data class Visit(val entries: List<TimedEntry>) {
    /** The earliest time. The first log can have a later one, made before a wrong clock was set back. */
    val start: OffsetDateTime get() = entries.minBy { it.at.toInstant() }.at
    val end: OffsetDateTime get() = entries.last().at

    /** The day the visit counts on: the day it started, even when it ran past midnight. */
    val date: LocalDate get() = start.toLocalDate()
}

/** Pure rules for visits. Nothing here reads the clock. */
object Visits {
    /**
     * The logs that count (not deleted), oldest first. Logs at the same instant keep file order. A
     * log made after the clock was set back comes after every log before it in the file: their
     * times are wrong, not its own.
     */
    fun timed(log: GymLog): List<TimedEntry> {
        var highest: Instant? = null
        return log.entries
            .filter { it.deletedAt == null }
            .mapNotNull { e -> time(e.loggedAt)?.let { TimedEntry(e, it) } }
            .map { e ->
                val own = e.at.toInstant()
                val before = highest
                val place = if (before != null && e.entry.afterClockSetBack) maxOf(own, before) else own
                highest = if (before == null) place else maxOf(before, place)
                e to place
            }
            .sortedBy { (_, place) -> place }
            .map { (e, _) -> e }
    }

    /**
     * All visits, oldest first. A log [gapHours] or more after the one before starts a new visit; so
     * does one that much earlier, made after the clock was set back.
     */
    fun of(log: GymLog, gapHours: Int): List<Visit> {
        val gap = Duration.ofHours(gapHours.toLong())
        val runs = mutableListOf<MutableList<TimedEntry>>()
        for (e in timed(log)) {
            val previous = runs.lastOrNull()?.last()
            if (previous != null && Duration.between(previous.at, e.at).abs() < gap) runs.last().add(e) else runs.add(mutableListOf(e))
        }
        return runs.map { Visit(it) }
    }

    /** The visit that is still going on at [now]: the newest one, until [gapHours] after its last log. */
    fun current(visits: List<Visit>, now: OffsetDateTime, gapHours: Int): Visit? =
        visits.lastOrNull()?.takeIf { now.isBefore(it.end.plusHours(gapHours.toLong())) }

    /**
     * For each exercise, its final log of every visit it was logged in, oldest first. Only a
     * visit's final value counts for best, so a typo corrected in the same visit does not.
     */
    fun finals(visits: List<Visit>): Map<String, List<TimedEntry>> {
        val out = LinkedHashMap<String, MutableList<TimedEntry>>()
        for (visit in visits) {
            val last = LinkedHashMap<String, TimedEntry>()
            for (e in visit.entries) last[e.entry.exerciseId] = e
            for ((id, e) in last) out.getOrPut(id) { mutableListOf() }.add(e)
        }
        return out
    }

    internal fun time(text: String): OffsetDateTime? = runCatching { OffsetDateTime.parse(text) }.getOrNull()
}

/** One line of the list. The gold flags say what changed in the visit that is going on. */
data class Row(
    val id: String,
    val name: String,
    val last: Double,
    val best: Double,
    val nameGold: Boolean,
    val lastGold: Boolean,
    val bestGold: Boolean,
)

/** Pure rules for the exercise list. */
object ListRules {
    /**
     * The exercises on the list, in the order it shows them: those in [GymLog.order] first, in
     * that order, then any others in the order they were added. Deleted exercises are left out.
     * An id that is in the file twice is listed once, by its first record.
     */
    fun listed(log: GymLog): List<ExerciseRec> {
        val deleted = log.deletions.map { it.exerciseId }.toSet()
        val live = log.exercises.filter { it.id !in deleted }.distinctBy { it.id }
        val byId = live.associateBy { it.id }
        val ordered = log.order.distinct().mapNotNull { byId[it] }
        val placed = ordered.map { it.id }.toSet()
        return ordered + live.filter { it.id !in placed }
    }

    /**
     * The list as [listed] shows it. Last is the newest log, best the highest of each visit's
     * final value. Gold marks what differs from when the current visit began; with no visit
     * going on, nothing is gold.
     */
    fun rows(log: GymLog, now: OffsetDateTime, gapHours: Int): List<Row> {
        val visits = Visits.of(log, gapHours)
        val current = Visits.current(visits, now, gapHours)
        val finals = Visits.finals(visits)
        val finalsBefore = if (current == null) finals else Visits.finals(visits.dropLast(1))
        return listed(log).map { ex ->
            val all = finals[ex.id].orEmpty()
            val last = all.lastOrNull()?.entry?.weight ?: 0.0
            val best = all.maxOfOrNull { it.entry.weight } ?: 0.0
            if (current == null) {
                Row(ex.id, ex.name, last, best, nameGold = false, lastGold = false, bestGold = false)
            } else {
                val before = finalsBefore[ex.id].orEmpty()
                val isNew = Visits.time(ex.createdAt)?.let { !it.isBefore(current.start) } ?: false
                val startName = log.renames
                    .firstOrNull { r -> r.exerciseId == ex.id && Visits.time(r.at)?.let { !it.isBefore(current.start) } == true }
                    ?.from ?: ex.name
                Row(
                    id = ex.id,
                    name = ex.name,
                    last = last,
                    best = best,
                    nameGold = isNew || ex.name != startName,
                    lastGold = isNew || last != (before.lastOrNull()?.entry?.weight ?: 0.0),
                    bestGold = isNew || best > (before.maxOfOrNull { it.entry.weight } ?: 0.0),
                )
            }
        }
    }

    /** The newest log of all, if any: what "Last log 20 min ago" is about. */
    fun lastLog(log: GymLog): OffsetDateTime? = Visits.timed(log).lastOrNull()?.at
}

/** One log in an exercise's history. */
data class LogLine(
    val entry: EntryRec,
    val at: OffsetDateTime,
    /** Change from the log before it; null for the first log. */
    val delta: Double?,
    /** True for the log that set the best. */
    val isBest: Boolean,
)

/** One point of an exercise's chart: its final weight of one visit. */
data class ChartPoint(val at: OffsetDateTime, val weight: Double, val isBest: Boolean)

/** Everything the exercise sheet and page show. */
data class ExerciseHistory(
    val last: Double,
    val best: Double,
    /** When the best was set; null when there is no log above 0. */
    val bestAt: OffsetDateTime?,
    /** One point per visit, in the order of their times. */
    val points: List<ChartPoint>,
    /** Every log, newest first. */
    val lines: List<LogLine>,
)

/** Pure rules for one exercise's history. */
object ExerciseRules {
    fun history(log: GymLog, exerciseId: String, gapHours: Int): ExerciseHistory {
        val finals = Visits.finals(Visits.of(log, gapHours))[exerciseId].orEmpty()
        val best = finals.maxOfOrNull { it.entry.weight } ?: 0.0
        // The first visit that reached the best set it.
        val bestEntry = finals.firstOrNull { it.entry.weight == best }?.takeIf { best > 0.0 }
        val mine = Visits.timed(log).filter { it.entry.exerciseId == exerciseId }
        val lines = mine.mapIndexed { i, e ->
            LogLine(
                entry = e.entry,
                at = e.at,
                delta = if (i == 0) null else e.entry.weight - mine[i - 1].entry.weight,
                isBest = e.entry.id == bestEntry?.entry?.id,
            )
        }
        return ExerciseHistory(
            last = mine.lastOrNull()?.entry?.weight ?: 0.0,
            best = best,
            bestAt = bestEntry?.at,
            // By time, also when the clock was set back: a line cannot run backwards.
            points = finals.map { ChartPoint(it.at, it.entry.weight, it.entry.id == bestEntry?.entry?.id) }
                .sortedBy { it.at.toInstant() },
            lines = lines.reversed(),
        )
    }

    /**
     * The points to draw for a chart that starts at [start] (null: everything). The value the
     * exercise stood at when the period began is carried to its start, so the line begins there.
     */
    fun chartPoints(points: List<ChartPoint>, start: OffsetDateTime?): List<ChartPoint> {
        if (start == null) return points
        val carried = points.lastOrNull { it.at.isBefore(start) }?.let { ChartPoint(start, it.weight, false) }
        return listOfNotNull(carried) + points.filter { !it.at.isBefore(start) }
    }
}

/** How far back a chart or a change looks. */
enum class Period(val label: String, private val amount: Long, private val unit: ChronoUnit?) {
    W2("2 weeks", 2, ChronoUnit.WEEKS),
    W4("4 weeks", 4, ChronoUnit.WEEKS),
    M3("3 months", 3, ChronoUnit.MONTHS),
    M6("6 months", 6, ChronoUnit.MONTHS),
    Y1("1 year", 1, ChronoUnit.YEARS),
    ALL("All time", 0, null);

    /** When the period that ends at [now] began; null for all time. */
    fun start(now: OffsetDateTime): OffsetDateTime? = unit?.let { now.minus(amount, it) }

    companion object {
        fun named(name: String?, fallback: Period): Period = entries.firstOrNull { it.name == name } ?: fallback
    }
}

/** One day of the visits calendar. A day has two states: visited or not. */
data class Day(val date: LocalDate, val visited: Boolean, val isToday: Boolean, val isFuture: Boolean)

/** What the top of the Stats page shows. */
data class VisitStats(
    val thisWeek: Int,
    val lastWeek: Int,
    /** Whole weeks, Monday to Sunday, oldest first; the last one is the current week. */
    val weeks: List<List<Day>>,
)

/** One exercise on the Stats page. */
data class ExerciseChange(
    val id: String,
    val name: String,
    val last: Double,
    val best: Double,
    /** Last minus what it was when the period began (or its first log, if that is later); null with no logs. */
    val change: Double?,
    /** The values behind the small trend line, oldest first. */
    val trend: List<Double>,
)

/** Pure rules for the Stats page. */
object StatsRules {
    /** Visits per week and the calendar of the last [weeks] weeks up to [today]'s week. */
    fun visits(visits: List<Visit>, today: LocalDate, weeks: Int = 6): VisitStats {
        val dates = visits.map { it.date }.toSet()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        fun count(weekStart: LocalDate) = (0L..6L).count { weekStart.plusDays(it) in dates }
        val grid = (weeks - 1 downTo 0).map { back ->
            val start = monday.minusWeeks(back.toLong())
            (0L..6L).map { d ->
                val date = start.plusDays(d)
                Day(date, date in dates, date == today, date.isAfter(today))
            }
        }
        return VisitStats(count(monday), count(monday.minusWeeks(1)), grid)
    }

    /** Every listed exercise with its change over [period], in list order. */
    fun changes(log: GymLog, now: OffsetDateTime, gapHours: Int, period: Period): List<ExerciseChange> {
        val finals = Visits.finals(Visits.of(log, gapHours))
        val start = period.start(now)
        return ListRules.listed(log).map { ex ->
            val all = finals[ex.id].orEmpty()
            val before = if (start == null) null else all.lastOrNull { it.at.isBefore(start) }
            val within = if (start == null) all else all.filter { !it.at.isBefore(start) }
            val series = (listOfNotNull(before) + within).map { it.entry.weight }
            val last = all.lastOrNull()?.entry?.weight
            ExerciseChange(
                id = ex.id,
                name = ex.name,
                last = last ?: 0.0,
                best = all.maxOfOrNull { it.entry.weight } ?: 0.0,
                change = if (last == null) null else last - series.first(),
                trend = series,
            )
        }
    }
}
