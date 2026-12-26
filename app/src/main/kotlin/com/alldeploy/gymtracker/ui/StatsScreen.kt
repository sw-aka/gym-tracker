package com.alldeploy.gymtracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alldeploy.gymtracker.GymRepository
import com.alldeploy.gymtracker.Settings
import com.alldeploy.gymtracker.SyncManager
import com.alldeploy.gymtracker.core.Day
import com.alldeploy.gymtracker.core.ExerciseChange
import com.alldeploy.gymtracker.core.Period
import com.alldeploy.gymtracker.core.StatsRules
import com.alldeploy.gymtracker.core.VisitStats
import com.alldeploy.gymtracker.core.Visits
import com.alldeploy.gymtracker.core.Weights
import kotlinx.coroutines.delay
import java.time.OffsetDateTime

/**
 * The Stats page: visits this week, a calendar of the last six weeks where a day is either
 * visited or not, then every exercise with its change over a period picked in a small menu.
 * Tapping an exercise opens its page.
 */
@Composable
fun StatsScreen(
    gym: GymRepository,
    settings: Settings,
    sync: SyncManager,
    messages: Messages,
    onSelectTab: (Tab) -> Unit,
    onOpenExercise: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val log by gym.log.collectAsStateWithLifecycle()
    val hours by settings.visitGapHours.collectAsStateWithLifecycle()
    val period by settings.changePeriod.collectAsStateWithLifecycle()
    val syncStatus by sync.status.collectAsStateWithLifecycle()
    val colors = listColors()
    var now by remember { mutableStateOf(OffsetDateTime.now()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { now = OffsetDateTime.now() }
    // Keeps "today" right when the page stays open past midnight.
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = OffsetDateTime.now()
        }
    }

    val current = log
    val visits = remember(current, hours, now) {
        current?.let { StatsRules.visits(Visits.of(it, hours), now.toLocalDate()) }
    }
    val changes = remember(current, hours, now, period) {
        current?.let { StatsRules.changes(it, now, hours, period) }.orEmpty()
    }

    Scaffold(
        topBar = {
            Row(
                modifier = Modifier
                    .headerInsets()
                    .pageWidth()
                    .padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Stats",
                    style = TextStyle(fontFamily = BarlowCondensed, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
                    color = colors.text,
                    modifier = Modifier.weight(1f).testTag("title"),
                )
                SyncIcon(syncStatus, colors, onOpenSettings)
                IconButton(onClick = onOpenSettings) { Icon(AppIcons.Outlined.Settings, contentDescription = "Settings", tint = colors.muted) }
            }
        },
        bottomBar = { GymNavBar(Tab.Stats, onSelectTab) },
        snackbarHost = { MessageHost(messages) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = pageInsets,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).pageWidth(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (visits != null) {
                item(key = "visits") { VisitsBlock(visits, colors) }
            }
            item(key = "exercises-heading") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("EXERCISES", style = sectionStyle, color = colors.muted, modifier = Modifier.weight(1f).semantics { heading() })
                    PeriodMenu(period, settings::setChangePeriod, tag = "change-period") {
                        if (it == Period.ALL) "Change since the start" else "Change in " + it.label
                    }
                }
            }
            if (current != null && changes.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Exercises you add to the list show here.",
                        style = TextStyle(fontFamily = Barlow, fontSize = 14.sp),
                        color = colors.muted,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
            }
            itemsIndexed(changes, key = { _, c -> c.id }) { index, change ->
                ChangeRow(index, change, colors) { onOpenExercise(change.id) }
            }
        }
    }
}

/** "3 visits this week", last week's count, and the calendar. */
@Composable
private fun VisitsBlock(stats: VisitStats, colors: ListColors) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                stats.thisWeek.toString(),
                style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Medium, fontSize = 40.sp, fontFeatureSettings = "tnum"),
                color = colors.text,
                modifier = Modifier.testTag("visits-this-week"),
            )
            Text(
                if (stats.thisWeek == 1) "visit this week" else "visits this week",
                style = TextStyle(fontFamily = Barlow, fontSize = 16.sp),
                color = colors.muted,
                modifier = Modifier.weight(1f).padding(start = 8.dp, bottom = 8.dp),
            )
            Text(
                "${stats.lastWeek} last week",
                style = TextStyle(fontFamily = Barlow, fontSize = 13.sp),
                color = colors.muted,
                modifier = Modifier.padding(bottom = 9.dp).testTag("visits-last-week"),
            )
        }
        CalendarGrid(stats, colors)
        Text(
            "${stats.weeks.size} weeks to today. A visit counts on the day it started, and a day counts once.",
            style = TextStyle(fontFamily = Barlow, fontSize = 12.sp),
            color = colors.muted,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** A row of small squares per week, under the first letters of the days. */
@Composable
private fun CalendarGrid(stats: VisitStats, colors: ListColors) {
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = calendarWords(stats.weeks) }) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp).clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("M", "T", "W", "T", "F", "S", "S").forEach { letter ->
                Text(
                    letter,
                    style = TextStyle(fontFamily = Barlow, fontSize = 12.sp),
                    color = colors.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        stats.weeks.forEach { week ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                week.forEach { day -> DayCell(day, colors, Modifier.weight(1f)) }
            }
        }
    }
}

/** One day: gold when there was a visit, plain when not. Today is outlined until it has one. */
@Composable
private fun DayCell(day: Day, colors: ListColors, modifier: Modifier) {
    val shape = RoundedCornerShape(4.dp)
    val base = modifier.height(14.dp)
    when {
        day.visited -> Box(base.background(colors.gold, shape).testTag("day-visited"))
        day.isToday -> Box(base.border(1.dp, colors.muted, shape))
        else -> Box(base.background(colors.line.copy(alpha = if (day.isFuture) 0.45f else 1f), shape))
    }
}

/** One exercise: its name, last and best, a small trend line and the change over the period. */
@Composable
private fun ChangeRow(index: Int, change: ExerciseChange, colors: ListColors, onClick: () -> Unit) {
    val amount = change.change?.let { Weights.format(it) }
    val (words, tint) = when {
        amount == null -> "-" to colors.muted
        amount == "0" -> "0" to colors.muted
        amount.startsWith("-") -> amount to gymColors.down
        else -> "+$amount" to gymColors.up
    }
    val spoken = changeWords(change.change)
    // With large text the numbers need the room of the trend line.
    val scale = textScale()
    val roomForTrend = LocalConfiguration.current.screenWidthDp - 124 - 58 * scale >= 100 * scale
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "open history", onClick = onClick).testTag("stat-$index")) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    change.name,
                    style = TextStyle(fontFamily = Barlow, fontSize = 16.sp),
                    color = colors.text,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (change.change == null) "No logs yet" else "Last ${Weights.format(change.last)}   Best ${Weights.format(change.best)}",
                    style = TextStyle(fontFamily = Barlow, fontSize = 12.5.sp, fontFeatureSettings = "tnum"),
                    color = colors.muted,
                )
            }
            if (roomForTrend) Sparkline(change.trend, tint, Modifier.width(70.dp).height(24.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                words,
                style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, fontFeatureSettings = "tnum"),
                color = tint,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(min = 58.dp * scale).testTag("change-$index").semantics { contentDescription = spoken },
            )
        }
        HorizontalDivider(color = colors.line, modifier = Modifier.padding(horizontal = 18.dp))
    }
}
