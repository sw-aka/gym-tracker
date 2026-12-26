package com.alldeploy.gymtracker

import com.alldeploy.gymtracker.core.DeletionRec
import com.alldeploy.gymtracker.core.EntryRec
import com.alldeploy.gymtracker.core.ExerciseRec
import com.alldeploy.gymtracker.core.GymLog
import com.alldeploy.gymtracker.core.GymLogFiles
import com.alldeploy.gymtracker.core.GymLogFormatException
import com.alldeploy.gymtracker.core.ListRules
import com.alldeploy.gymtracker.core.RenameRec
import com.alldeploy.gymtracker.core.Repair
import com.alldeploy.gymtracker.core.Repairs
import com.alldeploy.gymtracker.core.TimeWords
import com.alldeploy.gymtracker.core.Visits
import com.alldeploy.gymtracker.core.Weights
import com.alldeploy.gymtracker.core.newId
import com.alldeploy.gymtracker.git.DamagedHistoryException
import com.alldeploy.gymtracker.git.GitStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors

/**
 * [log] with a weight logged at [at], or null when that exercise already stood at that weight in the
 * visit going on at that moment. Logs made later do not matter (a minute of slack for clocks).
 *
 * A log later than [now] was made while the phone's clock was wrong. The new log then says when it
 * was typed in as well, which makes it the newest whatever that other log's time is.
 */
internal fun withWeight(
    log: GymLog,
    exerciseId: String,
    weight: Double,
    at: OffsetDateTime,
    gapHours: Int,
    entryId: String,
    now: OffsetDateTime,
): GymLog? {
    val all = Visits.timed(log)
    val until = all.filterNot { it.at.isAfter(at.plusMinutes(1)) }
    val current = Visits.current(Visits.of(log.copy(entries = until.map { it.entry }), gapHours), at, gapHours)
    val newest = until.lastOrNull { it.entry.exerciseId == exerciseId }
    val clockSetBack = all.any { it.at.isAfter(now) }
    // A log from the future may hide the one from this visit; then the weight is logged again.
    val seen = !clockSetBack || all.lastOrNull { it.entry.exerciseId == exerciseId }?.entry?.weight == weight
    if (seen && current != null && newest != null && !newest.at.isBefore(current.start) && newest.entry.weight == weight) return null
    // An old draft that is settled late belongs to its own time, not on top of what came after it.
    val past = all.filterNot { it.at.isAfter(now) }
    val isLate = past.any { it.entry.exerciseId == exerciseId && it.at.isAfter(at) } || past.any { !it.at.isBefore(at.plusHours(gapHours.toLong())) }
    val time = at.toString()
    return log.copy(
        entries = log.entries +
            EntryRec(entryId, exerciseId, weight = weight, loggedAt = time, addedAt = if (clockSetBack && !isLate) time else null),
    )
}

/**
 * The exercise list, kept in gym/ in the data repository.
 *
 * Every action re-reads the files, applies one change, writes the files that changed and
 * commits straight away. All of it runs on one background thread ("git"), so the UI thread
 * never touches disk or git.
 *
 * There are no sessions: every weight is a log with a time, and visits are worked out from
 * those times ([Visits]).
 *
 * @param gapHours the current "a visit ends after" setting.
 * @param onCommitted called (on the git thread) after every commit.
 */
class GymRepository(
    private val store: GitStore,
    private val gapHours: () -> Int,
    private val onCommitted: () -> Unit,
) {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "git") }.asCoroutineDispatcher()

    /** The git thread. Everything that reads or writes the repository runs on it. */
    val dispatcher: CoroutineDispatcher get() = thread

    private val scope = CoroutineScope(SupervisorJob() + thread + CoroutineExceptionHandler { _, e -> report(e) })

    private val _log = MutableStateFlow<GymLog?>(null)

    /** The list as last read or written; null until loaded, and while a restore runs. */
    val log: StateFlow<GymLog?> = _log

    private val _problem = MutableStateFlow<String?>(null)

    /** A sentence to show while saving or reading is failing, or after a damaged file was put back; else null. */
    val problem: StateFlow<String?> = _problem

    // Kept apart, so a commit that works does not hide that the list cannot be read. All are only
    // used on the git thread.
    private var readProblem: String? = null
        set(value) { field = value; showProblem() }
    private var saveProblem: String? = null
        set(value) { field = value; showProblem() }

    /**
     * The files that were put back, and from where. Kept next to the repository as well
     * ([GitStore.asideNote]) until the user has seen it and then changed something: files can be put
     * back while no screen is open, by a backup in the background.
     */
    private var repaired: Map<String, Repaired> = emptyMap()

    /** What is remembered of a [Repair]. */
    private data class Repaired(val source: Repair.Source, val at: OffsetDateTime?, val copyKept: Boolean)

    /** What [repaired] means, in words. */
    private var recovered: String? = null
        set(value) { field = value; showProblem() }

    @Volatile private var shown: String? = null

    /** Tells the repository that [message], taken from [problem], is on the screen. */
    fun problemShown(message: String) {
        shown = message
    }

    /** Test seam: called with the name of each step that puts files back, once it is done. */
    internal var afterRepairStep: (String) -> Unit = {}

    private fun showProblem() {
        _problem.value = readProblem ?: saveProblem ?: recovered
    }

    /** Opens the repository, reads the list and commits changes a killed process left behind. */
    fun load() {
        scope.launch {
            try {
                store.init()
            } catch (e: Exception) {
                readProblem = "The data on this phone could not be opened (" + (e.message ?: e.javaClass.simpleName) +
                    "). Nothing has been overwritten. Restart the app to try again."
                return@launch
            }
            repaired = readNote()
            commitPending()
        }
    }

    /**
     * Runs [action] in the repository's own scope, so it finishes even if the screen that
     * asked for it goes away, then hands its result to [done] on the main thread.
     */
    fun submit(action: suspend () -> String?, done: (String?) -> Unit) {
        scope.launch(NonCancellable) {
            val result = action()
            withContext(Dispatchers.Main) { done(result) }
        }
    }

    /**
     * Commits anything written but not committed yet, unless the files cannot be read. Safe to
     * call at any time.
     */
    suspend fun flush() = withContext(thread) { commitPending() }

    /** Makes the repository smaller when it is time to (see [GitStore.packHistory]). Changes can be made meanwhile. */
    suspend fun tidy() {
        flush()
        // Nothing depends on it, so whatever goes wrong (a full disk, no memory) waits for another start.
        withContext(Dispatchers.IO) { runCatching { store.packHistory() } }
    }

    /**
     * Logs a weight for an exercise, now or at [typedAt] when it was typed earlier. The same value
     * as its last log does nothing when the exercise was already logged in the visit that is going
     * on; on a new visit it is logged, so the visit and the exercise count even when the weight did
     * not change. The log gets [entryId], so the caller can see whether anything was logged.
     */
    suspend fun setWeight(exerciseId: String, weight: Double, entryId: String = newId(), typedAt: OffsetDateTime? = null): String? {
        val name = nameOf(exerciseId)
        return act("Set $name to ${Weights.format(weight)}") { log, now ->
            listed(log, exerciseId)
            val at = typedAt?.truncatedTo(ChronoUnit.SECONDS)?.takeIf { it.isBefore(now) } ?: now
            withWeight(log, exerciseId, weight, at, gapHours(), entryId, now)
        }
    }

    /** Adds a log for a time in the past: a visit, or an exercise, that was not logged then. */
    suspend fun addLog(exerciseId: String, weight: Double, at: OffsetDateTime): String? {
        val name = nameOf(exerciseId)
        return act("Add log for $name: ${Weights.format(weight)} on ${at.toLocalDate()}") { log, now ->
            listed(log, exerciseId)
            notInFuture(at, now)
            val time = at.truncatedTo(ChronoUnit.SECONDS).toString()
            log.copy(entries = log.entries + EntryRec(newId(), exerciseId, weight = weight, loggedAt = time, addedAt = now.toString()))
        }
    }

    /** Changes the weight or the time of a log. Changing nothing does nothing. */
    suspend fun editLog(entryId: String, weight: Double, at: OffsetDateTime): String? {
        val name = nameOf(_log.value?.entries?.firstOrNull { it.id == entryId }?.exerciseId)
        return act("Edit log for $name: ${Weights.format(weight)} on ${at.toLocalDate()}") { log, now ->
            val entry = liveEntry(log, entryId)
            val time = at.truncatedTo(ChronoUnit.SECONDS)
            val sameTime = runCatching { OffsetDateTime.parse(entry.loggedAt).toInstant() == time.toInstant() }.getOrDefault(false)
            if (entry.weight == weight && sameTime) return@act null
            if (!sameTime) notInFuture(time, now)
            val changed = entry.copy(weight = weight, loggedAt = if (sameTime) entry.loggedAt else time.toString(), editedAt = now.toString())
            log.copy(entries = log.entries.map { if (it.id == entryId) changed else it })
        }
    }

    /** Deletes a log. It is marked deleted and stays in the file, so nothing is lost. */
    suspend fun deleteLog(entryId: String): String? {
        val name = nameOf(_log.value?.entries?.firstOrNull { it.id == entryId }?.exerciseId)
        return act("Delete log for $name") { log, now ->
            val entry = liveEntry(log, entryId)
            log.copy(entries = log.entries.map { if (it.id == entryId) entry.copy(deletedAt = now.toString()) else it })
        }
    }

    /** Adds an exercise to the end of the list. */
    suspend fun addExercise(name: String): String? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        return act("Add $clean") { log, now ->
            log.copy(exercises = log.exercises + ExerciseRec(newId(), clean, now.toString()))
        }
    }

    /** Renames an exercise. It keeps its id, so its history stays with it. */
    suspend fun rename(exerciseId: String, name: String): String? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        return act("Rename ${nameOf(exerciseId)} to $clean") { log, now ->
            val exercise = listed(log, exerciseId)
            if (exercise.name == clean) return@act null
            log.copy(
                exercises = log.exercises.map { if (it.id == exerciseId) it.copy(name = clean) else it },
                renames = log.renames + RenameRec(exerciseId, exercise.name, clean, now.toString()),
            )
        }
    }

    /** Takes an exercise off the list. Its records stay, so its history is kept. */
    suspend fun deleteExercise(exerciseId: String): String? =
        act("Delete ${nameOf(exerciseId)}") { log, now ->
            listed(log, exerciseId)
            log.copy(
                deletions = log.deletions + DeletionRec(exerciseId, now.toString()),
                order = log.order - exerciseId,
            )
        }

    /** Shows the list in the order of [ids]. */
    suspend fun reorder(ids: List<String>): String? = act("Reorder exercises") { log, _ ->
        val shown = ListRules.listed(log).map { it.id }
        if (ids.sorted() != shown.sorted()) refuse("The list changed while it was being moved. Try again.")
        if (ids == shown) return@act null
        log.copy(order = ids)
    }

    /**
     * Swaps the whole repository (a restore) as one step on the git thread that cannot be
     * cancelled half way. Editing is off ([log] is null) until the new files are read.
     */
    suspend fun replaceRepository(swap: () -> Unit) = withContext(NonCancellable + thread) {
        commitPending()
        _log.value = null
        try {
            swap()
            saveProblem = null
            forgetRepairs() // They were about the files that are gone now.
        } finally {
            readLog()
        }
    }

    private class Refused(message: String) : Exception(message)

    private fun refuse(message: String): Nothing = throw Refused(message)

    private fun nameOf(exerciseId: String?): String =
        _log.value?.exercises?.firstOrNull { it.id == exerciseId }?.name.orEmpty()

    /** The exercise if it is still on the list, refusing otherwise. */
    private fun listed(log: GymLog, exerciseId: String): ExerciseRec =
        ListRules.listed(log).firstOrNull { it.id == exerciseId } ?: refuse("That exercise is not on the list any more.")

    /** The log if it exists and is not deleted, refusing otherwise. */
    private fun liveEntry(log: GymLog, entryId: String): EntryRec =
        log.entries.firstOrNull { it.id == entryId && it.deletedAt == null } ?: refuse("That log is not there any more.")

    /** A log cannot be later than now (a minute of slack for clocks and typing). */
    private fun notInFuture(at: OffsetDateTime, now: OffsetDateTime) {
        if (at.isAfter(now.plusMinutes(1))) refuse("A log cannot be in the future.")
    }

    /**
     * Reads the files, applies [change] and commits the result with [message]. [change] returns
     * null when there is nothing to do. Returns an error message, or null on success.
     */
    private suspend fun act(message: String, change: (GymLog, OffsetDateTime) -> GymLog?): String? =
        withContext(thread) {
            val current = readLog() ?: return@withContext readProblem
            val noticeSeen = recovered != null && recovered == shown
            val updated = try {
                change(current, now()) ?: return@withContext null
            } catch (e: Refused) {
                return@withContext e.message
            }
            try {
                val before = GymLogFiles.write(current)
                GymLogFiles.write(updated).forEach { (path, text) ->
                    if (before[path] != text || store.readFile(path) == null) store.writeFile(path, text)
                }
            } catch (e: Exception) {
                val message = "Could not save: " + (e.message ?: e.javaClass.simpleName) + ". That change was not saved."
                saveProblem = message
                readLog()
                return@withContext message
            }
            _log.value = updated
            if (noticeSeen) forgetRepairs()
            try {
                commit(message)
                null
            } catch (e: Exception) {
                report(e)
                saveProblem
            }
        }

    /** Reads the files first: what cannot be read is not committed, so it is never backed up either. */
    private fun commitPending() {
        if (readLog() == null) return
        try {
            commit("Save changes")
        } catch (e: Exception) {
            report(e)
        }
    }

    private fun commit(message: String) {
        val legacy = GymLogFiles.LEGACY.filter { path -> store.readFile(path)?.let { !GymLogFiles.isBlank(it) } ?: false }
        val paths = GymLogFiles.ALL.filter { store.readFile(it) != null } + legacy
        val id = store.commit(paths, message)
        saveProblem = null
        // The change is saved now: a backup that cannot be queued does not make it unsaved.
        if (id != null) runCatching { onCommitted() }
    }

    /**
     * Reads the files, putting back those that are damaged or gone (see [Repairs.plan]). When that
     * is not possible, or when reading fails for another reason, it throws and leaves every file
     * as it is.
     */
    private fun readFiles(): GymLog {
        val files = GymLogFiles.ALL.associateWith { store.readFile(it) }
        if (files.values.none { it == null }) {
            try {
                return GymLogFiles.read(files)
            } catch (_: GymLogFormatException) {
                // Looked at file by file below.
            }
        }
        val repairs = Repairs.plan(files, store::visitVersions)
        if (repairs.isEmpty()) return GymLogFiles.read(files)
        for (repair in repairs) if (repair.damaged) store.keepAside(repair.path)
        afterRepairStep("kept")
        // Written before anything is replaced: whatever happens next, the user gets to know.
        val all = readNote().toMutableMap()
        for (repair in repairs) {
            all.merge(repair.path, Repaired(repair.source, repair.at, copyKept = repair.damaged)) { old, new ->
                // The user may not have seen the old one yet, so the worse of the two is told.
                val worse = if (new.source > old.source) new else old
                worse.copy(copyKept = old.copyKept || new.copyKept)
            }
        }
        store.asideNote = all.entries.joinToString("") { (path, r) -> "$path ${r.source} ${r.at ?: "-"} ${r.copyKept}\n" }
        repaired = all
        shown = null
        afterRepairStep("noted")
        for (repair in repairs) {
            store.writeFile(repair.path, repair.text)
            afterRepairStep(repair.path)
        }
        return GymLogFiles.read(files + repairs.associate { it.path to it.text })
    }

    /** The files named in [GitStore.asideNote], one "path source time kept" on each line. */
    private fun readNote(): Map<String, Repaired> {
        val note = try {
            store.asideNote.orEmpty()
        } catch (_: IOException) {
            "" // Only the message is lost. The list must still load.
        }
        return note.lines().map { it.split(' ') }.filter { it.size == 4 }.mapNotNull { (path, name, time, kept) ->
            val source = Repair.Source.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
            path to Repaired(source, runCatching { OffsetDateTime.parse(time) }.getOrNull(), kept.toBoolean())
        }.toMap()
    }

    private fun forgetRepairs() {
        try {
            store.asideNote = null
            repaired = emptyMap()
            recovered = null
        } catch (_: IOException) {
            // It is shown again, and the next change tries again.
        }
    }

    /** Says which files were put back and what that means for the user's data; null when none were. */
    private fun notice(log: GymLog): String? {
        if (repaired.isEmpty()) return null
        fun named(source: Repair.Source) = repaired.filterValues { it.source == source }.entries
            .joinToString { (path, r) -> plainName(path) + r.at?.let { " from " + TimeWords.date(it) }.orEmpty() }
            .ifEmpty { null }
        val known = log.exercises.map { it.id }.toSet()
        val strays = GymLogFiles.EXERCISES in repaired && log.entries.any { it.exerciseId !in known }
        return listOfNotNull(
            named(Repair.Source.SAME_FILE)?.let { "Some characters could not be read and were replaced ($it)." },
            named(Repair.Source.LAST_SAVE)?.let { "Damaged or missing data was replaced with its last saved version ($it)." },
            named(Repair.Source.OLDER_SAVE)?.let {
                "Damaged data was replaced with a version older than the last save, so later changes are missing ($it)."
            },
            named(Repair.Source.NOTHING)?.let { "An empty or missing file was read as having no records ($it)." },
            "Some logs belong to an exercise that is no longer known; they are kept.".takeIf { strays },
            "The damaged copy is kept on this phone.".takeIf { repaired.values.any { it.copyKept } },
        ).joinToString(" ")
    }

    /** Reads the files into [log]. Returns null, with [readProblem] set, when they cannot be read. */
    private fun readLog(): GymLog? = try {
        readFiles().also {
            _log.value = it
            readProblem = null
            recovered = notice(it)
        }
    } catch (e: Exception) {
        val wayOut = when {
            e is GymLogFormatException && e.newer -> " Update the app to use it."
            e is GymLogFormatException || e is DamagedHistoryException ->
                " To go on, open Settings and restore from a backup that can be read."
            else -> ""
        }
        readProblem = "The exercise list cannot be read (" + (e.message ?: e.javaClass.simpleName) +
            "), so nothing can be changed. Nothing has been overwritten." + wayOut
        null
    }

    private fun report(e: Throwable) {
        if (e is DamagedHistoryException) {
            saveProblem = "The last save on this phone is damaged, so changes stay on this phone but cannot be backed up. " +
                "To go on, connect in Settings to the repository that has your backup and restore it."
            return
        }
        val why = if (e is GymLogFormatException) e.message else e.message ?: e.javaClass.simpleName
        saveProblem = "Could not save: $why. It will be tried again with the next change."
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS)
}

/** What the gym/ file at [path] holds, in words for the user. */
internal fun plainName(path: String): String = when (path) {
    GymLogFiles.EXERCISES -> "exercises"
    GymLogFiles.RENAMES -> "earlier names"
    GymLogFiles.ENTRIES -> "weights"
    GymLogFiles.DELETIONS -> "deleted exercises"
    GymLogFiles.ORDER -> "order of the list"
    else -> path
}
