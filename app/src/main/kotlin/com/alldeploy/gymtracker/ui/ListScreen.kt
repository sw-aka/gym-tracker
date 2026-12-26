package com.alldeploy.gymtracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alldeploy.gymtracker.GymRepository
import com.alldeploy.gymtracker.Settings
import com.alldeploy.gymtracker.SyncManager
import com.alldeploy.gymtracker.SyncStatus
import com.alldeploy.gymtracker.core.ListRules
import com.alldeploy.gymtracker.core.Row as ListRow
import com.alldeploy.gymtracker.core.TimeWords
import com.alldeploy.gymtracker.core.Visits
import com.alldeploy.gymtracker.core.Weights
import com.alldeploy.gymtracker.core.newId
import kotlinx.coroutines.delay
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** What is being edited in place. */
private sealed interface Edit {
    data class Weight(val id: String) : Edit
    data class Name(val id: String) : Edit
    data object Add : Edit
}

private val EditSaver = Saver<Edit?, String>(
    save = { edit ->
        when (edit) {
            null -> null
            is Edit.Weight -> "weight:${edit.id}"
            is Edit.Name -> "name:${edit.id}"
            Edit.Add -> "add"
        }
    },
    restore = { saved ->
        when {
            saved.startsWith("weight:") -> Edit.Weight(saved.removePrefix("weight:"))
            saved.startsWith("name:") -> Edit.Name(saved.removePrefix("name:"))
            else -> Edit.Add
        }
    },
)

/** The height of one line of the list, which grows with the phone's text size. Dragging relies on it. */
@Composable
private fun lineHeight(): Dp = 48.dp * textScale()

/**
 * The exercise list: the date and icons at the top, one line per exercise with its last and
 * best weight, "+ Add" under the list, and at the bottom when the last log was, over the bar
 * that switches to the stats.
 *
 * Tapping a line logs a new weight for it; holding it opens its history. Anything changed in
 * the visit that is going on is gold. "Edit" at the top turns the lines into ones that can be
 * renamed (tap the name), deleted or dragged into a new order.
 *
 * @param pending the weights being saved, in observable state that outlives this page.
 */
@Composable
fun ListScreen(
    gym: GymRepository,
    settings: Settings,
    sync: SyncManager,
    messages: Messages,
    pending: MutableList<PendingLog>,
    onSelectTab: (Tab) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val log by gym.log.collectAsStateWithLifecycle()
    val problem by gym.problem.collectAsStateWithLifecycle()
    val restoreProblem by sync.restoreProblem.collectAsStateWithLifecycle()
    val hours by settings.visitGapHours.collectAsStateWithLifecycle()
    val historySeen by settings.historySeen.collectAsStateWithLifecycle()
    val syncStatus by sync.status.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val haptics = LocalHapticFeedback.current
    val colors = listColors()

    // The clock the screen reads. It moves on every half minute and whenever the app comes back,
    // so a visit ends, and its gold clears, without anything being pressed.
    var now by remember { mutableStateOf(OffsetDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = OffsetDateTime.now()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { now = OffsetDateTime.now() }

    val saving = pending.toList()
    val current = remember(log, saving, hours, now) { log?.let { withPending(it, saving, hours, now) } }
    val logRows = remember(current, hours, now) { current?.let { ListRules.rows(it, now, hours) }.orEmpty() }
    val logged = remember(current) { current?.entries.orEmpty().filter { it.deletedAt == null }.map { it.exerciseId }.toSet() }
    val lastLog = remember(current) { current?.let { ListRules.lastLog(it) } }
    val visiting = remember(current, hours, now) {
        current != null && Visits.current(Visits.of(current, hours), now, hours) != null
    }

    // Edit mode, and the order of a drag in progress (or just dropped and not saved yet).
    var arranging by rememberSaveable { mutableStateOf(false) }
    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var askDelete by remember { mutableStateOf<ListRow?>(null) }
    val height = lineHeight()
    val lineHeightPx = with(LocalDensity.current) { height.toPx() }
    val listState = rememberLazyListState()
    val rows = dragOrder?.let { order ->
        val byId = logRows.associateBy { it.id }
        order.mapNotNull { byId[it] } + logRows.filter { it.id !in order }
    } ?: logRows
    val columns = weightColumns(rows)

    var edit by rememberSaveable(stateSaver = EditSaver) { mutableStateOf<Edit?>(null) }
    // What is typed in the open field, and what it said when it opened.
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var opening by rememberSaveable { mutableStateOf("") }
    // When the last key was pressed in it.
    var typedAt by rememberSaveable { mutableStateOf("") }
    // The exercise whose history sheet is open.
    var sheetFor by remember { mutableStateOf<String?>(null) }
    var exactTime by remember { mutableStateOf(false) }
    LaunchedEffect(exactTime) {
        if (exactTime) {
            delay(3_000)
            exactTime = false
        }
    }
    fun tell(message: String?) = messages.tell(message)

    // Writes run in the repository's own scope, so leaving the screen cannot drop them.
    fun run(action: suspend () -> String?) = gym.submit(action) { tell(it) }

    fun openField(field: Edit, text: String) {
        opening = text
        typedAt = OffsetDateTime.now().toString()
        draft = TextFieldValue(text, TextRange(0, text.length))
        edit = field
    }
    fun close() {
        edit = null
        // Otherwise focus moves on to the next control (the sync icon) and leaves it highlighted.
        focusManager.clearFocus()
    }
    // A field that is going away can still report a change or its lost focus; only the open one counts.
    fun type(field: Edit, value: TextFieldValue) {
        if (edit != field) return
        if (value.text != draft.text) typedAt = OffsetDateTime.now().toString()
        draft = value
    }
    fun cancel(field: Edit) {
        if (edit == field) close()
    }
    BackHandler(enabled = edit != null) { close() }

    // Saves a change to the list, with a tick that can be felt when something changed.
    fun save(action: suspend () -> String?) {
        now = OffsetDateTime.now()
        val before = gym.log.value
        gym.submit(action) { error ->
            if (error == null && gym.log.value !== before) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            tell(error)
        }
    }

    // Confirms a typed name.
    fun finish(field: Edit, action: suspend () -> String?) {
        if (edit != field) return
        close()
        save(action)
    }

    // Logs a weight and offers to undo it, unless there was nothing to log.
    fun logWeight(exerciseId: String, weight: Double, at: OffsetDateTime) {
        val name = logRows.firstOrNull { it.id == exerciseId }?.name.orEmpty()
        val entryId = newId()
        val shown = PendingLog(entryId, exerciseId, weight, at.truncatedTo(ChronoUnit.SECONDS))
        pending.add(shown)
        now = OffsetDateTime.now()
        val action: suspend () -> String? = {
            try {
                gym.setWeight(exerciseId, weight, entryId, at)
            } catch (e: Throwable) {
                // Without an answer the weight would look saved for good.
                "Could not save: " + (e.message ?: e.javaClass.simpleName)
            }
        }
        gym.submit(action) { error ->
            // The log is updated before this answer comes, so the row does not go back in between.
            pending.remove(shown)
            val logged = gym.log.value?.entries.orEmpty().any { it.id == entryId }
            when {
                error != null -> tell(error)
                logged -> {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    messages.say(loggedWords(name, weight, at, now)) { run { gym.deleteLog(entryId) } }
                }
                else -> messages.say("$name: ${Weights.format(weight)} is already logged for this visit")
            }
        }
    }

    // The tick on the number keyboard. It also logs an unchanged number, which is how a visit
    // where the weight stayed the same is recorded.
    fun confirmWeight(field: Edit.Weight) {
        if (edit != field) return
        val typed = draft.text
        val weight = Weights.parse(typed)
        when {
            typed.isBlank() -> close()
            weight == null -> messages.say(BAD_WEIGHT)
            else -> {
                close()
                logWeight(field.id, weight, OffsetDateTime.now())
            }
        }
    }

    // Settles a weight or a name, also of a new exercise, that is still open before something else is
    // opened. False means it has to stay open because it is not a number.
    fun settle(): Boolean {
        val field = edit
        if (field is Edit.Name && keepsName(opening, draft.text)) {
            val typed = draft.text
            save { gym.rename(field.id, typed) }
        }
        if (field == Edit.Add && draft.text.isNotBlank()) {
            val typed = draft.text
            save { gym.addExercise(typed) }
        }
        if (field !is Edit.Weight) return true
        when (val step = settleDraft(opening, draft.text, OffsetDateTime.parse(typedAt))) {
            DraftStep.KeepOpen -> {
                messages.say(BAD_WEIGHT)
                return false
            }
            DraftStep.Drop -> Unit
            is DraftStep.Log -> logWeight(field.id, step.weight, step.at)
        }
        return true
    }
    // The Tab key or a mouse took the focus. While the screen is being closed focus goes too, and then
    // the draft is kept for when it comes back.
    fun lostFocus(field: Edit.Weight) {
        if (edit == field && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && settle()) close()
    }
    fun leaveTo(action: () -> Unit) {
        if (!settle()) return
        close()
        action()
    }

    fun startDrag(id: String) {
        dragOrder = rows.map { it.id }
        dragId = id
        dragOffset = 0f
    }

    // Moves the dragged line one place up or down each time it is dragged half a line past its neighbour.
    fun drag(dy: Float) {
        val id = dragId ?: return
        // The drag's order (state, so it is current between frames), without any exercise that
        // left the list mid-drag, so a hidden id is never swapped with.
        val live = logRows.map { it.id }.toSet()
        val order = (dragOrder ?: return).filter { it in live }
        dragOffset += dy
        val i = order.indexOf(id)
        val to = when {
            dragOffset > lineHeightPx / 2 && i < order.lastIndex -> i + 1
            dragOffset < -lineHeightPx / 2 && i > 0 -> i - 1
            else -> return
        }
        // A list keeps its first visible line in place by key; keep the scroll where it is instead,
        // or moving the top line down would scroll the list.
        val first = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        dragOrder = order.toMutableList().apply { add(to, removeAt(i)) }
        dragOffset -= (to - i) * lineHeightPx
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        if (first == i || first == to) listState.requestScrollToItem(first, firstOffset)
    }

    // Saves the dropped order. Reorders run one after another on the git thread and one that
    // matches the saved order does nothing, so dragging back before the first is saved is safe.
    fun endDrag() {
        val order = dragOrder ?: return
        dragId = null
        dragOffset = 0f
        gym.submit({ gym.reorder(order) }) { error ->
            // A later move may still be waiting to be saved; its order stays on screen.
            if (dragId == null && dragOrder == order) dragOrder = null
            tell(error)
        }
    }

    // Moves a line without dragging, for screen readers, and keeps it on screen.
    fun move(id: String, to: Int) {
        if (dragId != null) return
        val order = rows.map { it.id }
        val from = order.indexOf(id)
        if (from < 0 || to !in order.indices) return
        val first = listState.firstVisibleItemIndex
        val lastShown = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        when {
            to < first -> listState.requestScrollToItem(to)
            to >= lastShown -> listState.requestScrollToItem(first + 1)
            from == first || to == first -> listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        }
        dragOrder = moved(order, id, to)
        endDrag()
    }

    fun toggleArranging() {
        if (dragId != null) endDrag()
        close()
        arranging = !arranging
    }
    BackHandler(enabled = edit == null && arranging) { toggleArranging() }

    // On a phone on its side the keyboard, the header and a message leave no room for the line that is open.
    val low = LocalConfiguration.current.screenHeightDp < 480
    Scaffold(
        topBar = {
            if (low && edit != null) {
                Spacer(Modifier.headerInsets())
            } else {
                ListHeader(
                    now = now,
                    syncStatus = syncStatus,
                    colors = colors,
                    arranging = arranging,
                    // "Edit" and "Done" are hidden while a field is open, so a typed name is not dropped.
                    fieldOpen = edit != null,
                    canArrange = rows.isNotEmpty(),
                    onArrange = ::toggleArranging,
                    onOpenSettings = { leaveTo(onOpenSettings) },
                )
            }
        },
        bottomBar = {
            if (edit == null && !arranging && current != null) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    LastLogLine(lastLog, visiting, now, exactTime, colors) { exactTime = !exactTime }
                    GymNavBar(Tab.List, onSelectTab)
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = pageInsets,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .pageWidth(),
        ) {
            problem?.let {
                LaunchedEffect(it) { gym.problemShown(it) }
                ProblemStrip(it)
            }
            if (restoreProblem != null) ProblemStrip(RESTORE_FAILED)
            if (rows.isNotEmpty() && !arranging) ColumnLabels(columns, colors)
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(top = if (arranging) 6.dp else 0.dp, bottom = 12.dp),
            ) {
                if (arranging) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                        val dragging = row.id == dragId
                        ArrangeLine(
                            index = index,
                            count = rows.size,
                            row = row,
                            colors = colors,
                            dragging = dragging,
                            draft = if (edit == Edit.Name(row.id)) draft else null,
                            // Lines are only all the same height, which dragging relies on, while no name is open.
                            canDrag = edit == null,
                            onRename = { if (edit != Edit.Name(row.id) && settle()) openField(Edit.Name(row.id), row.name) },
                            onType = { type(Edit.Name(row.id), it) },
                            onName = { typed -> finish(Edit.Name(row.id)) { gym.rename(row.id, typed) } },
                            onCancel = { cancel(Edit.Name(row.id)) },
                            onDelete = { askDelete = row },
                            onDragStart = { startDrag(row.id) },
                            onDrag = ::drag,
                            onDragEnd = ::endDrag,
                            onMove = { to -> move(row.id, to) },
                            modifier = Modifier
                                .zIndex(if (dragging) 1f else 0f)
                                .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                                .then(if (dragging) Modifier else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)),
                        )
                    }
                    return@LazyColumn
                }
                itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                    ExerciseLine(
                        index = index,
                        row = row,
                        hasLogs = row.id in logged,
                        columns = columns,
                        draft = if (edit == Edit.Weight(row.id)) draft else null,
                        colors = colors,
                        onTap = {
                            if (edit != Edit.Weight(row.id) && settle()) {
                                // Without a log there is no weight to confirm, and 0 would be logged by a stray tap.
                                openField(Edit.Weight(row.id), if (row.id in logged) Weights.format(row.last) else "")
                            }
                        },
                        onHold = { leaveTo { sheetFor = row.id; settings.setHistorySeen() } },
                        onType = { type(Edit.Weight(row.id), it) },
                        onDone = { confirmWeight(Edit.Weight(row.id)) },
                        onCancel = { lostFocus(Edit.Weight(row.id)) },
                    )
                }
                // Nothing can be added before the list is read.
                if (current == null) return@LazyColumn
                item(key = "add") {
                    AddLine(
                        draft = if (edit == Edit.Add) draft else null,
                        colors = colors,
                        onTap = { if (settle()) openField(Edit.Add, "") },
                        onType = { type(Edit.Add, it) },
                        onDone = { typed -> finish(Edit.Add) { gym.addExercise(typed) } },
                        onCancel = { cancel(Edit.Add) },
                    )
                }
                if (rows.isEmpty() || !historySeen) {
                    item(key = "hint") {
                        Text(
                            if (rows.isEmpty()) {
                                "Add an exercise, then tap it to log a weight." +
                                    if (syncStatus == SyncStatus.NotSetUp) " Have a backup? Connect to it in Settings to restore it." else ""
                            } else if (lastLog == null) {
                                "Tap an exercise to log a weight. Hold it for its history."
                            } else {
                                "Hold an exercise for its history."
                            },
                            style = TextStyle(fontFamily = Barlow, fontSize = 14.sp),
                            color = colors.muted,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp).testTag("hint"),
                        )
                    }
                }
            }
            // Under the list instead of floating over it, so it never covers a line, Add or the keyboard.
            SnackbarHost(messages.host)
        }
    }

    sheetFor?.let { id ->
        ExerciseSheet(gym, settings, id) { sheetFor = null }
    }

    askDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Delete ${row.name}?") },
            text = { Text("It leaves the list and stats. Its weights stay in your data files, but the app cannot bring it back.") },
            confirmButton = {
                TextButton(onClick = {
                    askDelete = null
                    run { gym.deleteExercise(row.id) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { askDelete = null }) { Text("Cancel") }
            },
        )
    }
}

/**
 * Today's date, "Edit", and the sync and settings icons. In edit mode only the date and "Done"
 * are shown.
 */
@Composable
private fun ListHeader(
    now: OffsetDateTime,
    syncStatus: SyncStatus,
    colors: ListColors,
    arranging: Boolean,
    fieldOpen: Boolean,
    canArrange: Boolean,
    onArrange: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .headerInsets()
            .pageWidth()
            .padding(start = 18.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            now.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)),
            style = TextStyle(fontFamily = BarlowCondensed, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
            color = colors.text,
            modifier = Modifier.weight(1f).testTag("title"),
        )
        if (arranging) {
            if (fieldOpen) {
                Spacer(Modifier.height(48.dp))
            } else {
                TextButton(onClick = onArrange, modifier = Modifier.heightIn(min = 48.dp).testTag("edit-list")) {
                    Text("Done", style = headerWord.copy(fontWeight = FontWeight.SemiBold), color = colors.gold)
                }
            }
            return@Row
        }
        if (canArrange && !fieldOpen) {
            TextButton(onClick = onArrange, modifier = Modifier.heightIn(min = 48.dp).testTag("edit-list")) {
                Text("Edit", style = headerWord, color = colors.muted)
            }
        }
        SyncIcon(syncStatus, colors, onOpenSettings)
        IconButton(onClick = onOpenSettings) { Icon(AppIcons.Outlined.Settings, contentDescription = "Settings", tint = colors.muted) }
    }
}

/**
 * "Last log 20 min ago" during a visit, "Last visit yesterday" between visits; nothing before
 * the first log. Tapping it shows the exact time for a moment.
 */
@Composable
private fun LastLogLine(
    lastLog: OffsetDateTime?,
    visiting: Boolean,
    now: OffsetDateTime,
    exact: Boolean,
    colors: ListColors,
    onToggleExact: () -> Unit,
) {
    if (lastLog == null) return
    val prefix = if (visiting) "Last log " else "Last visit "
    Text(
        prefix + if (exact) TimeWords.exact(lastLog, now) else TimeWords.relative(lastLog, now),
        style = MaterialTheme.typography.bodySmall,
        color = if (exact) colors.text else colors.muted,
        modifier = Modifier
            .clickable(onClick = onToggleExact)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("status-line"),
    )
}

/** Gold text with a soft glow that hugs each letter, for anything changed in the visit. */
@Composable
private fun changedStyle(base: TextStyle, gold: Boolean, colors: ListColors, plain: Color): TextStyle {
    if (!gold) return base.copy(color = plain)
    val blur = with(LocalDensity.current) { 6.dp.toPx() }
    return base.copy(
        color = colors.gold,
        shadow = Shadow(color = colors.gold.copy(alpha = colors.glowAlpha), offset = Offset.Zero, blurRadius = blur),
    )
}

private val headerWord = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Medium, fontSize = 17.sp)

private val lineStyle = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Normal, fontSize = 18.sp, fontFeatureSettings = "tnum")

/** The widths of the two weight columns and of the last weight while it is being typed, and how weights look. */
private class WeightColumns(val last: Dp, val best: Dp, val typing: Dp, val namesAbove: Boolean, val style: TextStyle)

/**
 * The columns are as wide as the widest weight on the list needs, so that the weights and the
 * labels above them line up, and a weight is never cut into another number.
 */
@Composable
private fun weightColumns(rows: List<ListRow>): WeightColumns {
    val scale = textScale()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = LocalConfiguration.current.screenWidthDp.toFloat()
    val style = lineStyle.copy(fontSize = weightSize(width, scale).sp)
    fun widest(weights: List<Double>): Dp = with(density) {
        weights.distinct().maxOfOrNull { measurer.measure(Weights.format(it), style).size.width }?.toDp() ?: 0.dp
    }
    return remember(rows, density, measurer, width) {
        val last = widest(rows.map { it.last }).coerceAtLeast(LAST_WIDTH.dp)
        val above = namesGoAbove(width, scale)
        // Large weights need a wider gap to read as two numbers. With the names above there is room.
        val best = (widest(rows.map { it.best }) + if (above) 10.dp else 0.dp).coerceAtLeast(BEST_WIDTH.dp)
        WeightColumns(last, best, TYPING_WIDTH.dp * scale, above, style)
    }
}

/**
 * "Last" and "Best" over the right edges of their columns, staying in place while the list scrolls.
 * Screen readers skip them, because every line says which weight is which.
 */
@Composable
private fun ColumnLabels(columns: WeightColumns, colors: ListColors) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 6.dp).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.End,
    ) {
        val style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = colors.muted)
        Text("Last", style = style, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(6.dp))
        Box(Modifier.widthIn(min = columns.best), contentAlignment = Alignment.CenterEnd) {
            Text("Best", style = style, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * One exercise: name on the left, last and best pushed right, or under the name when large text
 * leaves it no room. Tap logs a weight, hold opens its history.
 */
@Composable
private fun ExerciseLine(
    index: Int,
    row: ListRow,
    hasLogs: Boolean,
    columns: WeightColumns,
    draft: TextFieldValue?,
    colors: ListColors,
    onTap: () -> Unit,
    onHold: () -> Unit,
    onType: (TextFieldValue) -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
) {
    val line = Modifier
        .fillMaxWidth()
        .background(if (draft != null) colors.text.copy(alpha = 0.06f) else Color.Transparent)
        .combinedClickable(
            onClickLabel = "log a weight",
            onLongClickLabel = "open history",
            onLongClick = onHold,
            onClick = onTap,
        )
        .semantics { contentDescription = rowWords(row, hasLogs) }
        .heightIn(min = lineHeight())
        .padding(horizontal = 18.dp)
        .testTag("row-$index")
    NameAndWeights(
        above = columns.namesAbove,
        modifier = line,
        name = {
            ScrollingName(row.name, changedStyle(lineStyle, row.nameGold, colors, colors.text), Modifier.testTag("name-$index"))
        },
        weights = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val last = when {
                    columns.namesAbove -> Modifier.weight(1f)
                    draft == null -> Modifier.widthIn(min = columns.last)
                    else -> Modifier.width(columns.typing)
                }
                WeightCells(index, row, columns, last, draft, colors, onType, onDone, onCancel)
            }
        },
    )
}

/**
 * Puts the name before the weights, or [above] them. One layout for both, because swapping a Row for
 * a Column when the phone is turned would build a new field and drop the focus of the open one.
 */
@Composable
private fun NameAndWeights(above: Boolean, modifier: Modifier, name: @Composable () -> Unit, weights: @Composable () -> Unit) {
    Layout(
        modifier = modifier,
        content = {
            Box { name() }
            Box(propagateMinConstraints = true) { weights() }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val free = constraints.copy(minWidth = 0, minHeight = 0)
        val right = measurables[1].measure(if (above) free.copy(minWidth = width) else free)
        val room = if (above) width else (width - right.width - 10.dp.roundToPx()).coerceAtLeast(0)
        val left = measurables[0].measure(free.copy(maxWidth = room))
        val content = if (above) left.height + right.height else maxOf(left.height, right.height)
        val height = content.coerceAtLeast(constraints.minHeight)
        layout(width, height) {
            if (above) {
                val top = (height - content) / 2
                left.placeRelative(0, top)
                right.placeRelative(0, top + left.height)
            } else {
                val top = (height - right.height) / 2
                val name = left[FirstBaseline]
                val number = right[FirstBaseline]
                // The name is smaller than the weights, so they stand on one line.
                val onLine = name != AlignmentLine.Unspecified && number != AlignmentLine.Unspecified
                left.placeRelative(0, if (onLine) top + number - name else (height - left.height) / 2)
                right.placeRelative(width - right.width, top)
            }
        }
    }
}

/** The last weight, or the field it is typed into, in a box sized by [lastBox]; then the best weight. */
@Composable
private fun WeightCells(
    index: Int,
    row: ListRow,
    columns: WeightColumns,
    lastBox: Modifier,
    draft: TextFieldValue?,
    colors: ListColors,
    onType: (TextFieldValue) -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
) {
    Box(lastBox, contentAlignment = Alignment.CenterEnd) {
        if (draft != null) {
            InlineField(
                value = draft,
                onValueChange = onType,
                label = "Weight for ${row.name}",
                style = columns.style.copy(color = colors.text, textAlign = TextAlign.End),
                colors = colors,
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                tag = "weight-field",
                onDone = { onDone() },
                onCancel = onCancel,
            )
        } else {
            Text(
                Weights.format(row.last),
                style = changedStyle(columns.style, row.lastGold, colors, colors.text),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("last-$index"),
            )
        }
    }
    Spacer(Modifier.width(6.dp))
    Box(Modifier.widthIn(min = columns.best), contentAlignment = Alignment.CenterEnd) {
        Text(
            Weights.format(row.best),
            style = changedStyle(columns.style, row.bestGold, colors, colors.best),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("best-$index"),
        )
    }
}

/**
 * One exercise in edit mode: a red delete button, the name (tap it to rename), and a handle to
 * drag the line into a new place.
 */
@Composable
private fun ArrangeLine(
    index: Int,
    count: Int,
    row: ListRow,
    colors: ListColors,
    dragging: Boolean,
    draft: TextFieldValue?,
    canDrag: Boolean,
    onRename: () -> Unit,
    onType: (TextFieldValue) -> Unit,
    onName: (String) -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The handle's gesture outlives recompositions, so it calls the latest callbacks.
    val start by rememberUpdatedState(onDragStart)
    val move by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val fill = when {
        dragging -> MaterialTheme.colorScheme.surfaceVariant
        draft != null -> colors.text.copy(alpha = 0.06f).compositeOverBackground()
        else -> MaterialTheme.colorScheme.background
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(fill)
            // A name being typed wraps, so the line grows to show all of it.
            .then(if (draft != null) Modifier.heightIn(min = lineHeight()) else Modifier.height(lineHeight()))
            .padding(start = 2.dp, end = 4.dp)
            .testTag("row-$index"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onDelete, modifier = Modifier.size(48.dp).testTag("delete-$index")) {
            Icon(
                AppIcons.Rounded.RemoveCircle,
                contentDescription = "Delete ${row.name}",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.width(22.dp).height(22.dp),
            )
        }
        Box(Modifier.weight(1f).padding(end = 10.dp), contentAlignment = Alignment.CenterStart) {
            if (draft != null) {
                InlineField(
                    value = draft,
                    onValueChange = onType,
                    label = "Name of ${row.name}",
                    style = lineStyle.copy(color = colors.text),
                    colors = colors,
                    keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    tag = "name-field",
                    wrap = true,
                    onDone = onName,
                    onCancel = onCancel,
                )
            } else {
                Text(
                    row.name,
                    style = lineStyle.copy(color = colors.text),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = "rename", onClick = onRename)
                        .padding(vertical = 8.dp)
                        .testTag("name-$index"),
                )
            }
        }
        Box(
            modifier = Modifier
                .width(48.dp)
                .height(lineHeight())
                .pointerInput(row.id, canDrag) {
                    if (!canDrag) return@pointerInput
                    detectDragGestures(
                        onDragStart = { start() },
                        onDragEnd = { end() },
                        onDragCancel = { end() },
                        onDrag = { change, amount ->
                            change.consume()
                            move(amount.y)
                        },
                    )
                }
                .semantics(mergeDescendants = true) {
                    stateDescription = "${index + 1} of $count"
                    if (canDrag) {
                        fun action(label: String, to: Int) = CustomAccessibilityAction(label) {
                            onMove(to)
                            true
                        }
                        customActions = listOfNotNull(
                            if (index > 0) action("Move up", index - 1) else null,
                            if (index < count - 1) action("Move down", index + 1) else null,
                            if (index > 0) action("Move to top", 0) else null,
                        )
                    }
                }
                .testTag("handle-$index"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(AppIcons.Rounded.DragHandle, contentDescription = "Move ${row.name}", tint = if (canDrag) colors.muted else colors.faint)
        }
    }
}

/** This see-through colour as it looks on the page, so a line that uses it still hides lines moving under it. */
@Composable
private fun Color.compositeOverBackground(): Color {
    val under = MaterialTheme.colorScheme.background
    return Color(
        red = red * alpha + under.red * (1 - alpha),
        green = green * alpha + under.green * (1 - alpha),
        blue = blue * alpha + under.blue * (1 - alpha),
        alpha = 1f,
    )
}

/**
 * A name on one line. When it is too long it is cut after a whole letter and ends in "…";
 * dragging it sideways scrolls through the rest, and it slides back when let go.
 */
@Composable
private fun ScrollingName(name: String, style: TextStyle, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.isScrollInProgress) {
        if (!scroll.isScrollInProgress && scroll.value != 0) scroll.animateScrollTo(0)
    }
    // At rest a long name is cut after a whole letter and ends in "…". While it is dragged
    // the full name shows and scrolls. The cut copy has no touch handling, so drags reach
    // the scrolling one underneath.
    val cut = scroll.maxValue > 0 && scroll.value == 0 && !scroll.isScrollInProgress
    Box(modifier) {
        Text(
            name,
            style = style,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .horizontalScroll(scroll)
                .graphicsLayer { alpha = if (cut) 0f else 1f },
        )
        if (cut) {
            Text(
                name,
                style = style,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** "+  Add" under the list, or the field a new exercise's name is typed into. */
@Composable
private fun AddLine(
    draft: TextFieldValue?,
    colors: ListColors,
    onTap: () -> Unit,
    onType: (TextFieldValue) -> Unit,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = draft == null, onClick = onTap)
            .then(if (draft != null) Modifier.heightIn(min = lineHeight()) else Modifier.height(lineHeight()))
            .padding(horizontal = 18.dp)
            .testTag("add"),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (draft != null) {
            InlineField(
                value = draft,
                onValueChange = onType,
                label = "Name of the new exercise",
                style = lineStyle.copy(color = colors.text),
                colors = colors,
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                tag = "name-field",
                wrap = true,
                onDone = onDone,
                onCancel = onCancel,
            )
        } else {
            // Same size and left edge as the names above it, in the quiet colour of the best weights.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    AppIcons.Rounded.Add,
                    contentDescription = null,
                    tint = colors.best,
                    modifier = Modifier.padding(end = 6.dp).width(20.dp).height(20.dp),
                )
                Text("Add", style = lineStyle.copy(color = colors.best))
            }
        }
    }
}

/**
 * A plain field that takes focus straight away. The keyboard's action key (a tick) calls [onDone];
 * losing focus calls [onCancel]. The caller keeps the text and takes the field away, so a refused text stays.
 *
 * It is one line unless [wrap] is set. A wrapping field grows over as many lines as its text
 * needs, so a long name can be seen and corrected from start to end without scrolling; it
 * still holds one line of text, and Enter confirms it like the tick does.
 */
@Composable
private fun InlineField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    label: String,
    style: TextStyle,
    colors: ListColors,
    keyboard: KeyboardOptions,
    tag: String,
    wrap: Boolean = false,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        value = value,
        onValueChange = { typed ->
            if (wrap && '\n' in typed.text) {
                // Enter on a keyboard that has one: confirm, as the tick does.
                onDone(typed.text.replace("\n", ""))
            } else {
                onValueChange(typed)
            }
        },
        singleLine = !wrap,
        textStyle = style,
        cursorBrush = SolidColor(colors.gold),
        keyboardOptions = keyboard,
        keyboardActions = KeyboardActions(onDone = { onDone(value.text) }),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (wrap) Modifier.padding(vertical = 8.dp) else Modifier)
            .focusRequester(focus)
            .onFocusChanged {
                if (focused && !it.isFocused) onCancel()
                focused = it.isFocused
            }
            // TalkBack can read this instead of the text, so the text is part of it.
            .semantics { contentDescription = "$label, ${value.text}" }
            .testTag(tag),
    )
}

private const val RESTORE_FAILED = "The restore from the backup did not work. Open Settings to see why."

/** A sentence about something that went wrong, above the list. */
@Composable
private fun ProblemStrip(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    )
}
