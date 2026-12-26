package com.alldeploy.gymtracker.core

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random

/**
 * An exercise on the list. [sessionId] is only set on records written by earlier releases,
 * which had sessions; it is kept so those records are not changed.
 */
@Serializable
data class ExerciseRec(val id: String, val name: String, val createdAt: String, val sessionId: String? = null)

/** One rename of an exercise, kept so old names still lead to the same exercise. [sessionId] as in [ExerciseRec]. */
@Serializable
data class RenameRec(
    val exerciseId: String,
    val from: String,
    val to: String,
    val at: String,
    val sessionId: String? = null,
)

/**
 * An exercise taken off the list. The exercise, its renames and its weights all stay in the
 * files, so its history is kept. [sessionId] as in [ExerciseRec].
 */
@Serializable
data class DeletionRec(val exerciseId: String, val at: String, val sessionId: String? = null)

/**
 * One logged weight.
 *
 * @property loggedAt when the weight was lifted. For a log added afterwards this is the time
 *   that was picked, and [addedAt] is when it was typed in.
 * @property addedAt also set, equal to [loggedAt], on a log made while the file held a log from the
 *   future, as after the phone's clock was wrong and was set back (see [afterClockSetBack]).
 * @property editedAt set when the weight or time was changed afterwards.
 * @property deletedAt set when the log was deleted. It stays in the file but counts nowhere.
 * @property sessionId only on records written by earlier releases (see [ExerciseRec]).
 */
@Serializable
data class EntryRec(
    val id: String,
    val exerciseId: String,
    val sessionId: String? = null,
    val weight: Double,
    val loggedAt: String,
    val addedAt: String? = null,
    val editedAt: String? = null,
    val deletedAt: String? = null,
) {
    /** True for a log typed at the time it has while an earlier one was in the future: it is the newer one. */
    val afterClockSetBack: Boolean get() = addedAt != null && addedAt == loggedAt
}

/**
 * Everything in the gym/ folder. Lists are in file order, which is the order things happened,
 * except [order]: the exercise ids in the order the list shows them, set when rows are moved.
 */
data class GymLog(
    val exercises: List<ExerciseRec> = emptyList(),
    val renames: List<RenameRec> = emptyList(),
    val entries: List<EntryRec> = emptyList(),
    val deletions: List<DeletionRec> = emptyList(),
    val order: List<String> = emptyList(),
)

/**
 * Thrown when a gym/ file cannot be read. Nothing is written over such a file, except to put back
 * its last committed version, and never when it is [newer]: written by a later version of the app.
 */
class GymLogFormatException(
    message: String,
    cause: Throwable? = null,
    val newer: Boolean = false,
) : Exception(message, cause)

/**
 * Reads and writes the gym/ files. Each file is
 * `{"version":1,"items":[` then one compact record per line, then `]}`,
 * so every change shows in git as one changed line.
 */
object GymLogFiles {
    const val DIR = "gym"
    const val EXERCISES = "gym/exercises.json"
    const val RENAMES = "gym/renames.json"
    const val ENTRIES = "gym/entries.json"
    const val DELETIONS = "gym/deletions.json"
    const val ORDER = "gym/order.json"
    val ALL: List<String> = listOf(EXERCISES, RENAMES, ENTRIES, DELETIONS, ORDER)

    /**
     * Files written by earlier releases that are no longer read or written. They stay in the
     * repository as they are; a change one of those releases left uncommitted is still committed.
     */
    val LEGACY: List<String> = listOf("gym/sessions.json", "workout.md", "sessions.json")

    const val VERSION = 1

    private val reader = Json { ignoreUnknownKeys = true }
    // Fields that are null are left out, so a record only grows when it has something to say.
    private val writer = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    /**
     * Reads the log from file contents keyed by path. A missing (null) file is empty; a
     * blank one is damaged, because the app always writes at least the version.
     * @throws GymLogFormatException when a file is not a valid gym file, or is from a newer version.
     */
    fun read(files: Map<String, String?>): GymLog = GymLog(
        exercises = decode(files[EXERCISES], ExerciseRec.serializer(), EXERCISES),
        renames = decode(files[RENAMES], RenameRec.serializer(), RENAMES),
        entries = uniqueIds(decode(files[ENTRIES], EntryRec.serializer(), ENTRIES)),
        deletions = decode(files[DELETIONS], DeletionRec.serializer(), DELETIONS),
        order = decode(files[ORDER], String.serializer(), ORDER),
    )

    /** True when [text] holds nothing: only spaces, or the zero bytes a phone that lost power can leave. */
    fun isBlank(text: String): Boolean = text.all { it.isWhitespace() || it == '\u0000' }

    /** What is wrong with [text], the contents of the file at [path], or null when it can be read. */
    fun problem(path: String, text: String): GymLogFormatException? = try {
        read(mapOf(path to text))
        null
    } catch (e: GymLogFormatException) {
        e
    }

    /**
     * File contents keyed by path, records in list order. The map's order is the order to write
     * them in: the append-only records first, so a process killed half way leaves a rename or
     * deletion on record rather than a changed name with no record behind it.
     */
    fun write(log: GymLog): Map<String, String> = linkedMapOf(
        RENAMES to encode(log.renames, RenameRec.serializer()),
        ENTRIES to encode(log.entries, EntryRec.serializer()),
        DELETIONS to encode(log.deletions, DeletionRec.serializer()),
        EXERCISES to encode(log.exercises, ExerciseRec.serializer()),
        ORDER to encode(log.order, String.serializer()),
    )

    /**
     * Gives a log that repeats the id of one before it, as a file edited by hand can, an id of its
     * own. The same file always gets the same ids.
     */
    private fun uniqueIds(entries: List<EntryRec>): List<EntryRec> {
        val taken = entries.mapTo(HashSet()) { it.id }
        if (taken.size == entries.size) return entries
        val seen = HashSet<String>()
        return entries.map { entry ->
            if (seen.add(entry.id)) return@map entry
            entry.copy(id = generateSequence(2) { it + 1 }.map { "${entry.id}-$it" }.first { taken.add(it) })
        }
    }

    private fun <T> encode(items: List<T>, serializer: KSerializer<T>): String {
        val head = "{\"version\":$VERSION,\"items\":["
        if (items.isEmpty()) return "$head\n]}\n"
        return head + "\n" + items.joinToString(",\n") { writer.encodeToString(serializer, it) } + "\n]}\n"
    }

    private fun <T> decode(text: String?, serializer: KSerializer<T>, name: String): List<T> {
        if (text == null) return emptyList()
        if (isBlank(text)) throw GymLogFormatException("$name is empty")
        return try {
            // Some editors put a byte order mark in front.
            val root = reader.parseToJsonElement(text.removePrefix("\uFEFF")).jsonObject
            val version = root["version"]?.jsonPrimitive?.int ?: throw GymLogFormatException("$name has no version")
            if (version > VERSION) throw newer(name)
            val items = root["items"] as? JsonArray ?: throw GymLogFormatException("$name has no items")
            items.map { reader.decodeFromJsonElement(serializer, it) }
        } catch (e: SerializationException) {
            throw invalid(name, text, e)
        } catch (e: IllegalArgumentException) {
            throw invalid(name, text, e)
        }
    }

    // A newer version may write files this one cannot even parse, and those can be damaged too. The
    // version is at the front, so it still tells them apart.
    private val versionAtFront = Regex("^\\uFEFF?\\s*\\{\\s*\"version\"\\s*:\\s*\"?([0-9]+(?:\\.[0-9]+)?)")

    private fun invalid(name: String, text: String, cause: Exception): GymLogFormatException {
        val version = versionAtFront.find(text)?.groupValues?.get(1)?.toDouble()
        return if (version != null && version > VERSION) newer(name) else GymLogFormatException("$name is not valid", cause)
    }

    private fun newer(name: String) = GymLogFormatException("$name is from a newer version of the app", newer = true)
}

private const val ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789"

/** A new random record id: 12 characters of lowercase letters and digits. */
fun newId(): String = buildString {
    repeat(12) { append(ID_CHARS[Random.nextInt(ID_CHARS.length)]) }
}
