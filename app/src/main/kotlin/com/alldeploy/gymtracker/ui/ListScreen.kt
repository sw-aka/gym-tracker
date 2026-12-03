package com.alldeploy.gymtracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.RemoveCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What is being edited in place. */
private sealed interface Edit {
    data class Weight(val id: String) : Edit
    data class Name(val id: String) : Edit
    data object Add : Edit
}

/** The height of one line of the list. */
private val LineHeight = 40.dp

/**
 * The exercise list: the date and icons at the top, one line per exercise with its last and
 * best weight, "+ Add" under the list, and at the bottom when the last log was, over the bar
 * that switches to the stats.
 *
 * Tapping a line logs a new weight for it; holding it opens its history. Anything changed in
 * the visit that is going on is gold. "Edit" at the top turns the lines into ones that can be
 * renamed (tap the name), deleted or dragged into a new order.
 */
@Composable
fun ListScreen(
    gym: GymRepository,
    settings: Settings,
    sync: SyncManager,
    onSelectTab: (Tab) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val log by gym.log.collectAsStateWithLifecycle()
    val problem by gym.problem.collectAsStateWithLifecycle()
    val hours by settings.visitGapHours.collectAsStateWithLifecycle()
    val syncStatus by sync.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val focusManager = LocalFocusManager.current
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

    val current = log
    val logRows = remember(current, hours, now) { current?.let { ListRules.rows(it, now, hours) }.orEmpty() }
    val lastLog = remember(current) { current?.let { ListRules.lastLog(it) } }
    val visiting = remember(current, hours, now) {
        current != null && Visits.current(Visits.of(current, hours), now, hours) != null
    }

    // Edit mode, and the order of a drag in progress (or just dropped and not saved yet).
    var arranging by remember { mutableStateOf(false) }
    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var askDelete by remember { mutableStateOf<ListRow?>(null) }
    val lineHeightPx = with(LocalDensity.current) { LineHeight.toPx() }
    val listState = rememberLazyListState()
    val rows = dragOrder?.let { order ->
        val byId = logRows.associateBy { it.id }
        order.mapNotNull { byId[it] } + logRows.filter { it.id !in order }
    } ?: logRows

    var edit by remember { mutableStateOf<Edit?>(null) }
    // The exercise whose history sheet is open.
    var sheetFor by remember { mutableStateOf<String?>(null) }
    var exactTime by remember { mutableStateOf(false) }
    LaunchedEffect(exactTime) {
        if (exactTime) {
            delay(3_000)
            exactTime = false
        }
    }
    BackHandler(enabled = edit != null) { edit = null }

    fun tell(message: String?) {
        if (message != null) scope.launch { snackbar.showSnackbar(message) }
    }

    // Writes run in the repository's own scope, so leaving the screen cannot drop them.
    fun run(action: suspend () -> String?) = gym.submit(action) { tell(it) }

    // Confirms a typed change.
    fun finish(action: suspend () -> String?) {
        edit = null
        // Otherwise focus moves on to the next control (the sync icon) and leaves it highlighted.
        focusManager.clearFocus()
        now = OffsetDateTime.now()
        run(action)
    }
    fun cancel(field: Edit) {
        if (edit == field) {
            edit = null
            focusManager.clearFocus()
        }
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
        if (first == i || first == to) listState.requestScrollToItem(first, firstOffset)
    }

    // Saves the dropped order. Reorders run one after another on the git thread and one that
    // matches the saved order does nothing, so dragging back before the first is saved is safe.
    fun endDrag() {
        val order = dragOrder ?: return
        dragId = null
        dragOffset = 0f
        gym.submit({ gym.reorder(order) }) { error ->
            if (dragId == null) dragOrder = null
            tell(error)
        }
    }

    fun toggleArranging() {
        if (dragId != null) endDrag()
        edit = null
        focusManager.clearFocus()
        arranging = !arranging
    }
    BackHandler(enabled = edit == null && arranging) { toggleArranging() }

    Scaffold(
        topBar = {
            ListHeader(
                now = now,
                syncStatus = syncStatus,
                colors = colors,
                arranging = arranging,
                // "Edit" and "Done" are hidden while a field is open, so a typed name is not dropped.
                fieldOpen = edit != null,
                canArrange = rows.isNotEmpty(),
                onArrange = ::toggleArranging,
                onOpenSettings = onOpenSettings,
            )
        },
        bottomBar = {
            if (edit == null && !arranging && current != null) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    LastLogLine(lastLog, visiting, now, exactTime, colors) { exactTime = !exactTime }
                    GymNavBar(Tab.List, onSelectTab)
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
        ) {
            problem?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 6.dp, bottom = 12.dp)) {
                if (arranging) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                        val dragging = row.id == dragId
                        ArrangeLine(
                            index = index,
                            row = row,
                            colors = colors,
                            dragging = dragging,
                            renaming = edit == Edit.Name(row.id),
                            // Lines are only all the same height, which dragging relies on, while no name is open.
                            canDrag = edit == null,
                            onRename = { edit = Edit.Name(row.id) },
                            onName = { typed -> finish { gym.rename(row.id, typed) } },
                            onCancel = { cancel(Edit.Name(row.id)) },
                            onDelete = { askDelete = row },
                            onDragStart = { startDrag(row.id) },
                            onDrag = ::drag,
                            onDragEnd = ::endDrag,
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
                        editing = edit == Edit.Weight(row.id),
                        colors = colors,
                        onTap = { edit = Edit.Weight(row.id) },
                        onHold = {
                            edit = null
                            focusManager.clearFocus()
                            sheetFor = row.id
                        },
                        onWeight = { typed ->
                            val weight = Weights.parse(typed)
                            when {
                                typed.isBlank() -> cancel(Edit.Weight(row.id))
                                weight == null -> {
                                    cancel(Edit.Weight(row.id))
                                    tell("Enter a number from 0 to 9999")
                                }
                                else -> finish { gym.setWeight(row.id, weight) }
                            }
                        },
                        onCancel = { cancel(Edit.Weight(row.id)) },
                    )
                }
                item(key = "add") {
                    AddLine(
                        editing = edit == Edit.Add,
                        colors = colors,
                        onTap = { edit = Edit.Add },
                        onDone = { typed -> finish { gym.addExercise(typed) } },
                        onCancel = { cancel(Edit.Add) },
                    )
                }
            }
        }
    }

    sheetFor?.let { id ->
        ExerciseSheet(gym, settings, id) { sheetFor = null }
    }

    askDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { askDelete = null },
            title = { Text("Delete ${row.name}?") },
            text = { Text("It leaves the list. Its weights stay in your history.") },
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
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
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
                TextButton(onClick = onArrange, modifier = Modifier.height(48.dp).testTag("edit-list")) {
                    Text("Done", style = headerWord.copy(fontWeight = FontWeight.SemiBold), color = gymColors.accent)
                }
            }
            return@Row
        }
        if (canArrange && !fieldOpen) {
            TextButton(onClick = onArrange, modifier = Modifier.height(48.dp).testTag("edit-list")) {
                Text("Edit", style = headerWord, color = colors.muted)
            }
        }
        SyncIcon(syncStatus, colors, onOpenSettings)
        IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = colors.muted) }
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

/** One exercise: name on the left, last and best pushed right. Tap logs a weight, hold opens its history. */
@Composable
private fun ExerciseLine(
    index: Int,
    row: ListRow,
    editing: Boolean,
    colors: ListColors,
    onTap: () -> Unit,
    onHold: () -> Unit,
    onWeight: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (editing) colors.text.copy(alpha = 0.06f) else Color.Transparent)
            .combinedClickable(onClick = onTap, onLongClick = onHold)
            .height(LineHeight)
            .padding(horizontal = 18.dp)
            .testTag("row-$index"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(end = 10.dp)) {
            ScrollingName(row.name, changedStyle(lineStyle, row.nameGold, colors, colors.text), Modifier.testTag("name-$index"))
        }
        Box(Modifier.width(70.dp), contentAlignment = Alignment.CenterEnd) {
            if (editing) {
                InlineField(
                    initial = Weights.format(row.last),
                    selectAll = true,
                    style = lineStyle.copy(color = colors.text, textAlign = TextAlign.End),
                    colors = colors,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    tag = "weight-field",
                    onDone = onWeight,
                    onCancel = onCancel,
                )
            } else {
                Text(
                    Weights.format(row.last),
                    style = changedStyle(lineStyle, row.lastGold, colors, colors.text),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("last-$index"),
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Box(Modifier.width(62.dp), contentAlignment = Alignment.CenterEnd) {
            Text(
                Weights.format(row.best),
                style = changedStyle(lineStyle, row.bestGold, colors, colors.best),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag("best-$index"),
            )
        }
    }
}

/**
 * One exercise in edit mode: a red delete button, the name (tap it to rename), and a handle to
 * drag the line into a new place.
 */
@Composable
private fun ArrangeLine(
    index: Int,
    row: ListRow,
    colors: ListColors,
    dragging: Boolean,
    renaming: Boolean,
    canDrag: Boolean,
    onRename: () -> Unit,
    onName: (String) -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The handle's gesture outlives recompositions, so it calls the latest callbacks.
    val start by rememberUpdatedState(onDragStart)
    val move by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val fill = when {
        dragging -> MaterialTheme.colorScheme.surfaceVariant
        renaming -> colors.text.copy(alpha = 0.06f).compositeOverBackground()
        else -> MaterialTheme.colorScheme.background
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(fill)
            // A name being typed wraps, so the line grows to show all of it.
            .then(if (renaming) Modifier.heightIn(min = LineHeight) else Modifier.height(LineHeight))
            .padding(start = 6.dp, end = 4.dp)
            .testTag("row-$index"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onDelete, modifier = Modifier.width(40.dp).testTag("delete-$index")) {
            Icon(
                Icons.Rounded.RemoveCircle,
                contentDescription = "Delete ${row.name}",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.width(22.dp).height(22.dp),
            )
        }
        Box(Modifier.weight(1f).padding(start = 2.dp, end = 10.dp), contentAlignment = Alignment.CenterStart) {
            if (renaming) {
                InlineField(
                    initial = row.name,
                    selectAll = true,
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
                        .clickable(onClick = onRename)
                        .padding(vertical = 8.dp)
                        .testTag("name-$index"),
                )
            }
        }
        Box(
            modifier = Modifier
                .width(48.dp)
                .height(LineHeight)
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
                .testTag("handle-$index"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.DragHandle, contentDescription = "Move ${row.name}", tint = if (canDrag) colors.muted else colors.faint)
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
    editing: Boolean,
    colors: ListColors,
    onTap: () -> Unit,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !editing, onClick = onTap)
            .then(if (editing) Modifier.heightIn(min = LineHeight) else Modifier.height(LineHeight))
            .padding(horizontal = 18.dp)
            .testTag("add"),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (editing) {
            InlineField(
                initial = "",
                selectAll = false,
                style = lineStyle.copy(color = colors.text),
                colors = colors,
                keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                tag = "name-field",
                wrap = true,
                onDone = onDone,
                onCancel = onCancel,
            )
        } else {
            // Same size and left edge as the names above it, one step quieter than the best weights.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.Add,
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
 * A plain field that takes focus straight away, with [initial] selected so typing replaces it.
 * The keyboard's action key (a tick) calls [onDone]; losing focus cancels.
 *
 * It is one line unless [wrap] is set. A wrapping field grows over as many lines as its text
 * needs, so a long name can be seen and corrected from start to end without scrolling; it
 * still holds one line of text, and Enter confirms it like the tick does.
 */
@Composable
private fun InlineField(
    initial: String,
    selectAll: Boolean,
    style: TextStyle,
    colors: ListColors,
    keyboard: KeyboardOptions,
    tag: String,
    wrap: Boolean = false,
    onDone: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var value by remember {
        mutableStateOf(TextFieldValue(initial, if (selectAll) TextRange(0, initial.length) else TextRange(initial.length)))
    }
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        value = value,
        onValueChange = { typed ->
            if (wrap && '\n' in typed.text) {
                // Enter on a keyboard that has one: confirm, as the tick does.
                if (!finished) {
                    finished = true
                    onDone(typed.text.replace("\n", ""))
                }
            } else {
                value = typed
            }
        },
        singleLine = !wrap,
        textStyle = style,
        cursorBrush = SolidColor(colors.gold),
        keyboardOptions = keyboard,
        keyboardActions = KeyboardActions(onDone = {
            finished = true
            onDone(value.text)
        }),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (wrap) Modifier.padding(vertical = 8.dp) else Modifier)
            .focusRequester(focus)
            .onFocusChanged {
                if (focused && !it.isFocused && !finished) {
                    finished = true
                    onCancel()
                }
                focused = it.isFocused
            }
            .testTag(tag),
    )
}
