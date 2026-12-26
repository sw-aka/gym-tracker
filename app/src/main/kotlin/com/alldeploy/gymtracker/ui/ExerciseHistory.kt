package com.alldeploy.gymtracker.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alldeploy.gymtracker.GymRepository
import com.alldeploy.gymtracker.Settings
import com.alldeploy.gymtracker.core.ExerciseRec
import com.alldeploy.gymtracker.core.ExerciseRules
import com.alldeploy.gymtracker.core.GymLog
import com.alldeploy.gymtracker.core.ListRules
import com.alldeploy.gymtracker.core.LogLine
import com.alldeploy.gymtracker.core.TimeWords
import com.alldeploy.gymtracker.core.Weights
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which log dialog is open. */
internal sealed interface LogEdit {
    data object Add : LogEdit
    data class Change(val line: LogLine) : LogEdit
}

private val nameStyle = TextStyle(fontFamily = BarlowCondensed, fontWeight = FontWeight.SemiBold, fontSize = 24.sp)

/**
 * An exercise's history in a sheet over the list, opened by holding its row: last and best, the
 * chart, every log (tap one to change it) and a button to add a log that was missed.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ExerciseSheet(gym: GymRepository, settings: Settings, exerciseId: String, onDismiss: () -> Unit) {
    val log by gym.log.collectAsStateWithLifecycle()
    val current = log
    val exercise = current?.let { l -> ListRules.listed(l).firstOrNull { it.id == exerciseId } }
    if (current == null || exercise == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val colors = listColors()
    var edit by remember { mutableStateOf<LogEdit?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }) {
            Text(
                exercise.name,
                style = nameStyle,
                color = colors.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp).testTag("sheet-name").semantics { heading() },
            )
            HistoryContent(
                log = current,
                exercise = exercise,
                settings = settings,
                chartHeight = 104.dp,
                showAxis = false,
                fill = false,
                surface = MaterialTheme.colorScheme.surfaceContainer,
                onEdit = { edit = it },
            )
            OutlinedButton(
                onClick = { edit = LogEdit.Add },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .heightIn(min = 48.dp)
                    .testTag("add-log"),
                border = androidx.compose.foundation.BorderStroke(1.5.dp, colors.gold),
            ) {
                Icon(AppIcons.Rounded.Add, contentDescription = null, tint = colors.gold, modifier = Modifier.size(20.dp))
                Text("Add a missed log", color = colors.gold, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
    LogDialogs(gym, exercise, edit) { edit = null }
}

/** An exercise's history as a page, opened from the Stats page: a taller chart with its values, then every log. */
@Composable
fun ExerciseScreen(
    gym: GymRepository,
    settings: Settings,
    exerciseId: String,
    messages: Messages,
    onBack: () -> Unit,
    onSelectTab: (Tab) -> Unit,
) {
    val log by gym.log.collectAsStateWithLifecycle()
    val current = log
    val exercise = current?.let { l -> ListRules.listed(l).firstOrNull { it.id == exerciseId } }
    val colors = listColors()
    var edit by remember { mutableStateOf<LogEdit?>(null) }
    Scaffold(
        topBar = {
            Row(
                modifier = Modifier
                    .headerInsets()
                    .pageWidth()
                    .padding(start = 4.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(AppIcons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.text)
                }
                Text(
                    exercise?.name.orEmpty(),
                    style = nameStyle.copy(fontSize = 22.sp),
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp).testTag("title").semantics { heading() },
                )
                if (exercise != null) {
                    TextButton(onClick = { edit = LogEdit.Add }, modifier = Modifier.testTag("add-log")) {
                        Text("+ Add log", color = colors.gold, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
            }
        },
        bottomBar = { GymNavBar(Tab.Stats, onSelectTab) },
        snackbarHost = { MessageHost(messages) },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = pageInsets,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).pageWidth()) {
            if (current != null && exercise != null) {
                HistoryContent(
                    log = current,
                    exercise = exercise,
                    settings = settings,
                    chartHeight = 180.dp,
                    showAxis = true,
                    fill = true,
                    surface = MaterialTheme.colorScheme.background,
                    onEdit = { edit = it },
                )
            } else if (current != null) {
                // The exercise was deleted while this page was open.
                LaunchedEffect(Unit) { onBack() }
            }
        }
    }
    if (exercise != null) LogDialogs(gym, exercise, edit) { edit = null }
}

/** The summary line with the period menu, the chart, and the timeline of logs. */
@Composable
private fun ColumnScope.HistoryContent(
    log: GymLog,
    exercise: ExerciseRec,
    settings: Settings,
    chartHeight: Dp,
    showAxis: Boolean,
    fill: Boolean,
    surface: Color,
    onEdit: (LogEdit) -> Unit,
) {
    val colors = listColors()
    val hours by settings.visitGapHours.collectAsStateWithLifecycle()
    val period by settings.chartPeriod.collectAsStateWithLifecycle()
    val now = remember(log) { OffsetDateTime.now() }
    val history = remember(log, exercise.id, hours) { ExerciseRules.history(log, exercise.id, hours) }
    val start = period.start(now)
    val points = remember(history, start) { ExerciseRules.chartPoints(history.points, start) }

    val summaryAndChart: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val summary = when {
                history.lines.isEmpty() -> "No logs yet"
                history.bestAt == null -> "Last ${Weights.format(history.last)}"
                else -> "Last ${Weights.format(history.last)}   ·   Best ${Weights.format(history.best)} on ${TimeWords.day(history.bestAt!!, now)}"
            }
            Text(
                summary,
                style = TextStyle(fontFamily = Barlow, fontSize = 14.sp),
                color = colors.muted,
                modifier = Modifier.weight(1f).testTag("summary"),
            )
            PeriodMenu(period, settings::setChartPeriod, tag = "chart-period")
        }
        LineChart(
            points = points,
            start = start,
            now = now,
            colors = colors,
            showAxis = showAxis,
            modifier = Modifier.fillMaxWidth().height(chartHeight).padding(horizontal = 18.dp),
        )
    }
    // On a phone on its side the chart would leave no room for the logs, so it scrolls with them.
    val short = LocalConfiguration.current.screenHeightDp < 480
    if (!short) summaryAndChart()

    // The timeline: a heading per month, then that month's logs, newest first.
    val months = remember(history) { history.lines.groupBy { YearMonth.from(it.at) }.toList() }
    LazyColumn(
        modifier = Modifier.fillMaxWidth().weight(1f, fill = fill),
        contentPadding = PaddingValues(top = 8.dp, bottom = 8.dp),
    ) {
        if (short) {
            item(key = "chart") { Column { summaryAndChart() } }
        }
        var index = 0
        months.forEach { (month, lines) ->
            item(key = "month-$month") {
                Text(
                    TimeWords.monthHeading(lines.first().at, now),
                    style = sectionStyle,
                    color = colors.muted,
                    modifier = Modifier.padding(start = 24.dp, top = 10.dp, bottom = 4.dp).semantics { heading() },
                )
            }
            lines.forEach { line ->
                val i = index++
                item(key = line.entry.id) {
                    LogRow(line, now, colors, surface, Modifier.testTag("log-$i")) { onEdit(LogEdit.Change(line)) }
                }
            }
        }
    }
}

/** One log on the timeline: its dot on the rail, the weight, the change, and when. */
@Composable
private fun LogRow(line: LogLine, now: OffsetDateTime, colors: ListColors, surface: Color, modifier: Modifier, onClick: () -> Unit) {
    // With large text the date goes under the weight.
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "change this log", onClick = onClick)
            .heightIn(min = 48.dp)
            .drawBehind {
                val fromStart = 32.dp.toPx()
                val cx = if (layoutDirection == LayoutDirection.Rtl) size.width - fromStart else fromStart
                drawLine(colors.line, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2.dp.toPx())
                val centre = Offset(cx, size.height / 2)
                if (line.isBest) {
                    drawCircle(colors.gold, radius = 6.dp.toPx(), center = centre)
                } else {
                    drawCircle(surface, radius = 5.dp.toPx(), center = centre)
                    drawCircle(colors.best, radius = 4.5.dp.toPx(), center = centre, style = Stroke(width = 2.dp.toPx()))
                }
            }
            .padding(start = 40.dp, end = 24.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Weights.format(line.entry.weight),
                style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Medium, fontSize = 20.sp, fontFeatureSettings = "tnum"),
                color = if (line.isBest) colors.gold else colors.text,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 10.dp).testTag("log-weight"),
            )
            val delta = line.delta?.let { Weights.format(it) }?.takeIf { it != "0" }
            if (delta != null) {
                val up = !delta.startsWith("-")
                Text(
                    if (up) "+$delta" else delta,
                    style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 12.sp),
                    color = if (up) gymColors.up else colors.muted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 12.dp)
                        .background((if (up) gymColors.up else colors.faint).copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        val tag = when {
            line.isBest -> "Best"
            line.entry.editedAt != null -> "edited"
            line.entry.addedAt != null && !line.entry.afterClockSetBack -> "added"
            else -> null
        }
        Row(Modifier.padding(start = 10.dp).align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
            if (tag != null) {
                Text(
                    tag,
                    style = TextStyle(fontFamily = Barlow, fontWeight = if (line.isBest) FontWeight.SemiBold else FontWeight.Normal, fontSize = 12.sp),
                    color = if (line.isBest) colors.gold else colors.muted,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            Text(
                TimeWords.logWhen(line.at, now),
                style = TextStyle(fontFamily = Barlow, fontSize = 13.sp, fontFeatureSettings = "tnum"),
                color = colors.muted,
            )
        }
    }
}

/** Shows the dialog for [edit], if any, and sends what it confirms to the repository. */
@Composable
private fun LogDialogs(gym: GymRepository, exercise: ExerciseRec, edit: LogEdit?, onClose: () -> Unit) {
    if (edit == null) return
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    fun tell(message: String?) {
        if (message != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
    LogDialog(
        exerciseName = exercise.name,
        edit = edit,
        onDismiss = onClose,
        onSave = { weight, at ->
            onClose()
            val before = gym.log.value
            gym.submit({
                when (edit) {
                    LogEdit.Add -> gym.addLog(exercise.id, weight, at)
                    is LogEdit.Change -> gym.editLog(edit.line.entry.id, weight, at)
                }
            }) { error ->
                if (error == null && gym.log.value !== before) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                tell(error)
            }
        },
        onDelete = { line ->
            onClose()
            gym.submit({ gym.deleteLog(line.entry.id) }) { tell(it) }
        },
    )
}

private val dateWords = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.UK)
private val timeWords = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)

/**
 * Add a log, or change one: its weight, its date and its time. A log being changed can also be
 * deleted, with a second press to confirm.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun LogDialog(
    exerciseName: String,
    edit: LogEdit,
    onDismiss: () -> Unit,
    onSave: (Double, OffsetDateTime) -> Unit,
    onDelete: (LogLine) -> Unit,
) {
    val colors = listColors()
    val zone = remember { ZoneId.systemDefault() }
    val line = (edit as? LogEdit.Change)?.line
    // A log is shown at the time its own clock showed, as the timeline shows it.
    val initial = remember { line?.at?.toLocalDateTime() ?: LocalDateTime.now(zone) }
    val initialTime = remember { initial.toLocalTime().withSecond(0).withNano(0) }
    var date by remember { mutableStateOf(initial.toLocalDate()) }
    var time by remember { mutableStateOf(initialTime) }
    val startText = line?.let { Weights.format(it.entry.weight) }.orEmpty()
    var weight by remember { mutableStateOf(TextFieldValue(startText, TextRange(0, startText.length))) }
    var error by remember { mutableStateOf<String?>(null) }
    var timeError by remember { mutableStateOf<String?>(null) }
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun save() {
        val value = Weights.parse(weight.text)
        if (value == null) {
            error = BAD_WEIGHT
            return
        }
        val now = OffsetDateTime.now()
        // With the date and time left as they were, a changed log keeps its exact time (seconds
        // and all) and a new one is logged now.
        val moved = date != initial.toLocalDate() || time != initialTime
        val picked = LocalDateTime.of(date, time)
        val at = when {
            // A log made in another time zone stays in that zone's offset, so moving it by five
            // minutes on its own clock moves it by five minutes, not by the hours between the zones.
            moved && line != null && line.at.offset != zone.rules.getOffset(line.at.toInstant()) -> picked.atOffset(line.at.offset)
            moved -> picked.atZone(zone).toOffsetDateTime()
            line != null -> line.at
            else -> now
        }
        // A log whose time was not touched is not checked: its weight can always be corrected.
        if (moved && at.isAfter(now.plusMinutes(1))) {
            timeError = "A log cannot be in the future"
            return
        }
        onSave(value, at)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (line == null) "Add log" else "Edit log") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).semantics { testTagsAsResourceId = true }) {
                Text(exerciseName, style = MaterialTheme.typography.bodyLarge, color = colors.muted)
                if (line == null) {
                    Text(
                        "For a visit you did not log. It goes into the history on the day you pick.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                OutlinedTextField(
                    value = weight,
                    onValueChange = {
                        weight = it
                        error = null
                    },
                    label = { Text("Weight") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { message -> { Text(message) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).focusRequester(focus).testTag("log-weight-field"),
                )
                PickerField("Date", date.format(dateWords), AppIcons.Outlined.CalendarToday, "log-date") { pickDate = true }
                PickerField("Time", time.format(timeWords), AppIcons.Outlined.Schedule, "log-time") { pickTime = true }
                timeError?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 16.dp, top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            FlowRow(
                modifier = Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true },
                horizontalArrangement = if (line == null) Arrangement.End else Arrangement.SpaceBetween,
            ) {
                if (line != null) {
                    TextButton(onClick = { if (confirmDelete) onDelete(line) else confirmDelete = true }, modifier = Modifier.testTag("log-delete")) {
                        Text(if (confirmDelete) "Really delete?" else "Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                Row {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(onClick = ::save, modifier = Modifier.testTag("log-save")) { Text(if (line == null) "Add" else "Save") }
                }
            }
        },
    )

    if (pickDate) {
        val today = remember { LocalDate.now(zone).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        val thisYear = remember { LocalDate.now(zone).year }
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today
                override fun isSelectableYear(year: Int) = year <= thisYear
            },
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        timeError = null
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            confirmButton = {
                TextButton(onClick = {
                    time = LocalTime.of(state.hour, state.minute)
                    timeError = null
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } },
            text = { TimePicker(state) },
        )
    }
}

/**
 * A field that shows a value and opens a picker when pressed, instead of taking typing. The button
 * lies over the field, because a text field answers a click by taking focus, not by opening anything.
 */
@Composable
private fun PickerField(label: String, value: String, icon: ImageVector, tag: String, onClick: () -> Unit) {
    val focusManager = LocalFocusManager.current
    Box(Modifier.padding(top = 10.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { Icon(icon, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().focusProperties { canFocus = false }.clearAndSetSemantics {},
        )
        Box(
            Modifier
                .matchParentSize()
                // The outline starts half a label below the top of the field.
                .padding(top = 8.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .clickable(onClickLabel = "change", role = Role.Button) {
                    // The weight field would bring the keyboard back over the dialog.
                    focusManager.clearFocus()
                    onClick()
                }
                .semantics { contentDescription = "$label, $value" }
                .testTag(tag),
        )
    }
}
