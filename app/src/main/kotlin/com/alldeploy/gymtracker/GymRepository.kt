package com.alldeploy.gymtracker

import com.alldeploy.gymtracker.core.DeletionRec
import com.alldeploy.gymtracker.core.EntryRec
import com.alldeploy.gymtracker.core.ExerciseRec
import com.alldeploy.gymtracker.core.GymLog
import com.alldeploy.gymtracker.core.GymLogFiles
import com.alldeploy.gymtracker.core.GymLogFormatException
import com.alldeploy.gymtracker.core.ListRules
import com.alldeploy.gymtracker.core.RenameRec
import com.alldeploy.gymtracker.core.Visits
import com.alldeploy.gymtracker.core.Weights
import com.alldeploy.gymtracker.core.newId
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

    /** A sentence to show while saving or reading is failing; null when all is well. */
    val problem: StateFlow<String?> = _problem

    /** Why a lost file could not be put back. Nothing is read or changed then. */
    private var notPutBack: Exception? = null

    /** True while the files cannot be read, so the message about it is not taken away by a commit. */
    private var unreadable = false

    /** Shown until the next change, after a damaged file was found. */
    private var notice: String? = null

    /** Opens the repository, puts back what a power cut emptied, commits changes a killed process left behind and reads the list. */
    fun load() {
        scope.launch {
            store.init()
            putBackLostFiles()
            commitPending()
            readLog()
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

    /** True when the list was opened and cannot be read, so nothing is shown and nothing can be changed. */
    suspend fun isLocked(): Boolean = withContext(thread) { unreadable && _log.value == null }

    /** Commits anything written but not committed yet. Safe to call at any time. */
    suspend fun flush() = withContext(thread) { commitPending() }

    /**
     * Logs a weight for an exercise, now. The same value as its last log does nothing when the
     * exercise was already logged in the visit that is going on; on a new visit it is logged,
     * so the visit and the exercise count even when the weight did not change.
     */
    suspend fun setWeight(exerciseId: String, weight: Double): String? {
        val name = nameOf(exerciseId)
        return act("Set $name to ${Weights.format(weight)}") { log, now ->
            listed(log, exerciseId)
            val hours = gapHours()
            val current = Visits.current(Visits.of(log, hours), now, hours)
            val newest = Visits.timed(log).lastOrNull { it.entry.exerciseId == exerciseId }
            val loggedThisVisit = current != null && newest != null && !newest.at.isBefore(current.start)
            if (loggedThisVisit && newest?.entry?.weight == weight) return@act null
            log.copy(entries = log.entries + EntryRec(newId(), exerciseId, weight = weight, loggedAt = now.toString()))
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
        _log.value = null
        try {
            commitPending()
            swap()
            notice = null
        } finally {
            putBackLostFiles()
            unreadable = false
            commitPending()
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
            val current = try {
                readFiles()
            } catch (e: Exception) {
                return@withContext unreadable(e)
            }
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
                _problem.value = "Could not save: " + (e.message ?: e.javaClass.simpleName) + ". That change was not saved."
                readLog()
                return@withContext _problem.value
            }
            _log.value = updated
            notice = null
            try {
                commit(message)
                null
            } catch (e: Exception) {
                report(e)
                _problem.value
            }
        }

    /**
     * Gives a data file that is blank its last committed contents. The app never empties one, so a
     * power cut did (or an edit of the backup). The exercises and weights are also put back when the
     * file is missing. The other files can be missing for good: old releases did not write them.
     * They also stay blank when the history cannot be read, so they never lock the list.
     */
    private fun putBackLostFiles() {
        notPutBack = null
        var putBack = false
        var lost = false
        for (path in GymLogFiles.ALL) {
            val needed = path in GymLogFiles.NEEDED
            try {
                val now = store.readFile(path)
                if (now != null && !GymLogFiles.isBlank(now)) continue
                if (now == null && !needed) continue
                val text = store.lastContent(path)
                if (text != null) {
                    store.writeFile(path, text)
                    putBack = true
                } else if (now != null && needed) {
                    lost = true
                }
            } catch (e: Exception) {
                if (needed) notPutBack = e
            }
        }
        if (putBack) notice = "A damaged file was replaced by its last saved version. Check your latest weights."
        if (lost) notice = "A damaged file could not be recovered on this phone, so exercises or weights are missing. If you have a backup, restore it."
    }

    private fun commitPending() {
        try {
            commit("Save changes")
        } catch (e: Exception) {
            report(e)
        }
    }

    private fun commit(message: String) {
        // A blank file is damaged. Committing it would send it to the backup.
        val paths = (GymLogFiles.ALL + GymLogFiles.LEGACY).filter { path -> store.readFile(path)?.let { !GymLogFiles.isBlank(it) } == true }
        if (store.commit(paths, message) != null) onCommitted()
        // Git leaves such a file out without a word, and the app would call it backed up.
        store.leftOut(paths)?.let { throw IOException("a .gitignore file in the repository leaves out $it") }
        if (!unreadable) _problem.value = notice
    }

    private fun readFiles(): GymLog {
        notPutBack?.let { throw it }
        return GymLogFiles.read(GymLogFiles.ALL.associateWith { store.readFile(it) }).also { unreadable = false }
    }

    private fun readLog() {
        try {
            _log.value = readFiles()
        } catch (e: Exception) {
            unreadable(e)
        }
    }

    private fun unreadable(e: Exception): String {
        unreadable = true
        val message = "The exercise list cannot be read (" + (e.message ?: e.javaClass.simpleName) +
            "), so nothing can be changed. Nothing has been overwritten." +
            // Only then does Connect offer a restore.
            if (_log.value == null) " If you have a backup, open Settings and tap Connect." else ""
        _problem.value = message
        return message
    }

    private fun report(e: Throwable) {
        // That the list is locked matters more, and stays true.
        if (unreadable) return
        val why = if (e is GymLogFormatException) e.message else e.message ?: e.javaClass.simpleName
        // The same power cut can lose weights and damage git, so say both.
        _problem.value = listOfNotNull(notice, "Could not save: $why. It will be tried again with the next change.").joinToString(" ")
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS)
}
