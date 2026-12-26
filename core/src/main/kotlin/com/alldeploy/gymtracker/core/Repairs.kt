package com.alldeploy.gymtracker.core

import java.io.IOException
import java.time.OffsetDateTime

/** A file as one commit has it: its [text], null when it is not in there, and the commit's time. */
data class SavedVersion(val text: String?, val at: OffsetDateTime)

/**
 * New contents for a gym/ file that cannot be used as it is.
 *
 * @property at when the version that is used was still the current one; null when [text] does not
 *   come from a commit.
 * @property damaged true when there is a damaged file, false when the file is missing.
 */
data class Repair(val path: String, val text: String, val source: Source, val at: OffsetDateTime?, val damaged: Boolean) {
    /** Where the contents come from, the best first. */
    enum class Source {
        /** The file itself. Only characters that could not be read were replaced. */
        SAME_FILE,

        /** The version in the last commit. */
        LAST_SAVE,

        /** An earlier version: the one in the last commit cannot be read either. */
        OLDER_SAVE,

        /** Nowhere: the file starts empty. */
        NOTHING,
    }
}

/** Works out how to put damaged gym/ files back. Changes nothing itself. */
object Repairs {
    /** Ends a text that was read from bytes that are not valid UTF-8, so it never passes as a good file. */
    const val BAD_BYTES = "\uFFFD"

    /** Without these there is nothing to show, so an empty one is only taken for "no records" when it never had any. */
    private val NEEDED = setOf(GymLogFiles.EXERCISES, GymLogFiles.ENTRIES)

    /**
     * What to put back so that [files] (contents by path, null when missing) can be read. The app
     * never deletes or empties a file, so one that is damaged, or missing though it is in the last
     * commit, gets its newest committed version that can be read.
     *
     * Never stricter than the releases before it, which read any bytes and took a blank or missing
     * file for no records: a file they could read is kept as it is but for its bad characters, and
     * a blank or missing file without a good version starts empty. For exercises and logs that is
     * only so when every commit could be read and all versions are blank: then nothing is lost.
     *
     * @param visitVersions hands a file's committed versions to a function, newest first, until it
     *   returns false. The first is the last commit's. It throws when a commit cannot be read.
     * @throws GymLogFormatException when a file has no version to go back to, or when the file or
     *   the version to go back to is from a newer version of the app.
     */
    fun plan(files: Map<String, String?>, visitVersions: (String, (SavedVersion) -> Boolean) -> Unit): List<Repair> {
        val problems = files.mapValues { (path, text) -> text?.let { GymLogFiles.problem(path, it) } }
        problems.values.firstOrNull { it?.newer == true }?.let { throw it }
        return files.mapNotNull { (path, text) ->
            val problem = problems[path] ?: if (text == null && isCommitted(path, visitVersions)) {
                GymLogFormatException("$path is missing")
            } else {
                return@mapNotNull null
            }
            repair(path, text, problem, visitVersions)
        }
    }

    /**
     * Refuses a backup whose current [files] are damaged. Going back to an older version, as [plan]
     * does, would undo newer changes made to the backup, and the next push would make that final.
     * Only a blank file, which earlier releases could leave behind, may be put back from before.
     * Exercises and logs that never held anything are refused as well: there is nothing to restore.
     */
    fun checkBackup(files: Map<String, String?>, visitVersions: (String, (SavedVersion) -> Boolean) -> Unit) {
        for ((path, text) in files) {
            if (text == null || GymLogFiles.isBlank(text) || usable(path, text) != null) continue
            GymLogFiles.problem(path, text)?.let { throw it }
        }
        val empty = plan(files, visitVersions).firstOrNull { it.source == Repair.Source.NOTHING && it.path in NEEDED }
        empty?.let { GymLogFiles.problem(it.path, files[it.path].orEmpty()) }?.let { throw it }
    }

    /**
     * Refuses a backup whose current [files] have no exercises or no logs file, when an earlier
     * version has it or when the other one is there. The app always writes both, an empty one too,
     * and never deletes one: it was lost, and the list would silently be shown without it.
     */
    fun checkComplete(files: Map<String, String?>, visitVersions: (String, (SavedVersion) -> Boolean) -> Unit) {
        val hasOne = NEEDED.any { files[it] != null }
        for (path in NEEDED) {
            if (files[path] != null) continue
            var wasThere = false
            if (!hasOne) visitVersions(path) { wasThere = it.text != null; !wasThere }
            if (hasOne || wasThere) throw GymLogFormatException("$path is missing")
        }
    }

    /** [text] if it can be read, without its [BAD_BYTES] mark if it has one; null when it cannot. */
    fun usable(path: String, text: String): String? =
        listOf(text, text.removeSuffix(BAD_BYTES)).firstOrNull { GymLogFiles.problem(path, it) == null }

    private fun isCommitted(path: String, visitVersions: (String, (SavedVersion) -> Boolean) -> Unit): Boolean {
        var committed = false
        try {
            visitVersions(path) { committed = it.text != null; false }
        } catch (e: IOException) {
            // The list can be shown without the other files.
            if (path in NEEDED) throw e
        }
        return committed
    }

    private fun repair(
        path: String,
        text: String?,
        problem: GymLogFormatException,
        visitVersions: (String, (SavedVersion) -> Boolean) -> Unit,
    ): Repair {
        val damaged = text != null
        text?.let { usable(path, it) }?.let { return Repair(path, it, Repair.Source.SAME_FILE, null, damaged) }
        val isBlank = text == null || GymLogFiles.isBlank(text)
        var hadContent = false
        var good: Repair? = null
        var source = Repair.Source.LAST_SAVE
        try {
            visitVersions(path) { version ->
                val saved = version.text
                val readable = saved?.let { usable(path, it) }
                if (readable != null) {
                    good = Repair(path, readable, source, version.at, damaged)
                } else if (saved != null) {
                    // Going further back would undo what the newer version of the app wrote.
                    GymLogFiles.problem(path, saved)?.let { if (it.newer) throw it }
                }
                if (saved != null && !GymLogFiles.isBlank(saved)) hadContent = true
                source = Repair.Source.OLDER_SAVE
                good == null
            }
        } catch (e: IOException) {
            if (!isBlank || path in NEEDED) throw e
        }
        good?.let { return it }
        if (!isBlank || (path in NEEDED && hadContent)) throw problem
        return Repair(path, GymLogFiles.write(GymLog()).getValue(path), Repair.Source.NOTHING, null, damaged)
    }
}
