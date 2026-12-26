package com.alldeploy.gymtracker.git

import com.alldeploy.gymtracker.core.GymLogFiles
import com.alldeploy.gymtracker.core.GymLogFormatException
import com.alldeploy.gymtracker.core.Repairs
import com.alldeploy.gymtracker.core.SavedVersion
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.dircache.DirCacheEditor
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.errors.ConfigInvalidException
import org.eclipse.jgit.errors.CorruptObjectException
import org.eclipse.jgit.errors.IncorrectObjectTypeException
import org.eclipse.jgit.errors.MissingObjectException
import org.eclipse.jgit.errors.PackMismatchException
import org.eclipse.jgit.errors.RepositoryNotFoundException
import org.eclipse.jgit.internal.storage.pack.PackWriter
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.NullProgressMonitor
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Ref
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.storage.pack.PackConfig
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.util.io.NullOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.OffsetDateTime
import java.util.zip.ZipException

private const val BRANCH = "main"
private const val MAIN_REF = "refs/heads/main"
private const val TIMEOUT_SECONDS = 30
private const val AUTHOR_NAME = "Gym Tracker"
private const val AUTHOR_EMAIL = "gymtracker@localhost"

/**
 * A remote repository.
 *
 * @property url the remote's git URL (an SSH URL, or a path for a repository on disk).
 * @property transport the transport setup for [url], or null for the JGit default.
 */
data class Remote(val url: String, val transport: TransportConfigCallback? = null)

/** How the local history relates to the remote's `main` branch. */
enum class RemoteState { EMPTY, IN_SYNC, LOCAL_AHEAD, RESTORE_AVAILABLE, UNRELATED, REMOTE_AHEAD, DIVERGED }

/** A restore was refused before anything was replaced. The message is a sentence for the user. */
class RestoreRefusedException(message: String) : Exception(message)

/** Reading a file's history came to a version that is damaged. */
class DamagedHistoryException(cause: Throwable? = null) :
    java.io.IOException("an earlier version of a file is damaged as well", cause)

/** Outcome of [GitStore.push]. */
sealed interface PushResult {
    /** The remote accepted new commits. */
    data object Ok : PushResult

    /** The remote already had the local commit. */
    data object UpToDate : PushResult

    /**
     * The remote refused the update; nothing was changed there. [remoteMovedOn] is true when it has
     * commits the phone does not have; otherwise [reason] is what the server said. [damagedHere] is
     * true when the phone made the remote's last commit itself and lost it (see [GitStore.init]).
     * [hasGap] is true when an earlier commit on the phone cannot be read, so no remote can take
     * the phone's history. The other two then say nothing.
     */
    data class Rejected(
        val reason: String,
        val remoteMovedOn: Boolean,
        val damagedHere: Boolean = false,
        val hasGap: Boolean = false,
    ) : PushResult
}

/**
 * The local git repository that holds the app's data files.
 *
 * Local operations are synchronized on this instance; fetch and push take a separate network lock
 * so they never hold up a commit. Each operation opens the repository and
 * closes it again, so the folder can be moved by [adoptRemote]. Reads and writes of working tree
 * files take no lock.
 *
 * @property dir the repository folder (the folder that contains `.git`).
 */
class GitStore(val dir: File) {

    // Fetch and push can take a long time on a bad connection. They take this lock, not the
    // store's own, so commits and reads never wait for the network. JGit allows a commit while a
    // push or fetch is reading the same repository. Lock order: networkLock, then this.
    private val networkLock = Any()

    /** Whether [init] ran in this process. */
    private var hasStarted = false

    /**
     * Creates the repository with branch `main` if it does not exist yet, and mends what a power
     * cut has damaged in it. Calling it again does nothing.
     */
    @Synchronized
    fun init() {
        // A restore interrupted between its two renames leaves no repository folder at all. The
        // old one is still next door: put it back rather than start empty.
        if (!dir.exists()) {
            val old = replacedFolders().maxByOrNull { it.key }?.value
            // An empty repository would hide it for good. Without one, [readFile] says what is wrong
            // and the next start tries again.
            if (old != null && !old.renameTo(dir)) return
        }
        // A process killed in the middle of a commit leaves this lock behind and every later
        // commit would fail. Only this app uses the repository and init runs before anything
        // else, so a lock found here is always stale.
        for (lock in listOf("index.lock", "HEAD.lock", "config.lock", "refs/heads/$BRANCH.lock")) {
            File(dir, ".git/$lock").delete()
        }
        if (!isRepo()) {
            dir.mkdirs()
            Git.init().setDirectory(dir).setInitialBranch(BRANCH).call().close()
        }
        // Only the first time: later a fetch or [packHistory] can be writing such files.
        if (!hasStarted) HistoryPacker.removeLeftovers(dir)
        hasStarted = true
        completeHalfMade()
        mendHead()
        mendConfig()
        // First, so that mended objects reach the disk too.
        syncCommits(dir)
        mendObjects()
        mendBranch()
        removeLeftoverClones()
    }

    /**
     * Makes a repository usable that the very first start was cut off in: no app data was ever in it, but
     * git cannot open it and will not make it again. Only what is missing is added, nothing is deleted.
     *
     * Any file but those that git writes first (an object, a log, a data file, anything unknown), and
     * any folder next door that is left of earlier data, can mean that there was a history. Then
     * everything stays as it is, so the app says that something is wrong and does not start empty.
     */
    private fun completeHalfMade() {
        try {
            if (!cannotBeOpened()) return
            val nextDoor = dir.absoluteFile.parentFile?.list() ?: return
            if (nextDoor.any { it.startsWith("${dir.name}-replaced-") || it == asideFolder.name }) return
            val git = File(dir, ".git")
            val head = File(git, "HEAD")
            val config = File(git, "config")
            // The last one is there when this was itself stopped while it wrote HEAD.
            val known = listOf(head, config, File(git, "HEAD.tmp")).map { it.toPath() }
            val isEmpty = Files.walk(dir.toPath()).use { all -> all.allMatch { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) || it in known } }
            if (!isEmpty) return
            val line = "ref: $MAIN_REF\n"
            if (head.exists() && !line.startsWith(head.readText().trimEnd('\u0000'))) return
            // Only a repository that came from a backup has one.
            if (config.exists() && "[remote" in config.readText()) return
            for (folder in listOf("objects/info", "objects/pack", "refs/heads", "refs/tags")) {
                Files.createDirectories(File(git, folder).toPath())
            }
            replaceFile(head, line)
        } catch (_: java.io.IOException) {
            // As in mendObjects.
        } catch (_: java.io.UncheckedIOException) {
        }
    }

    /** Writes git's HEAD file again when a power cut emptied it. This app only ever has one branch. */
    private fun mendHead() {
        val head = File(dir, ".git/HEAD")
        try {
            if (!File(dir, ".git/objects").isDirectory || !File(dir, ".git/refs").isDirectory) return
            if (head.exists() && head.readText().any { it != '\u0000' && !it.isWhitespace() }) return
            replaceFile(head, "ref: $MAIN_REF\n")
        } catch (_: java.io.IOException) {
            // As in mendObjects.
        }
    }

    /**
     * Removes empty object files and writes the current files' objects again if they are missing.
     * A power cut can leave an object file empty. JGit takes it for a good one and never writes it
     * again, so a later commit with the same content could not be read.
     */
    private fun mendObjects() {
        try {
            for (file in looseObjects()) {
                // Size first: years of use leave thousands of these files.
                if (file.length() != 0L || !OBJECT_FILE.matches(file.name)) continue
                if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file.toPath())
            }
            writeFileObjects()
        } catch (_: Exception) {
            // Nothing is worse than before. Reading or committing reports what is wrong.
        }
    }

    /** The files in the object folders. Their names are not checked. */
    private fun looseObjects(): List<File> =
        File(dir, ".git/objects").listFiles { f -> OBJECT_FOLDER.matches(f.name) }.orEmpty()
            .flatMap { it.listFiles().orEmpty().toList() }

    /** Writes the objects of the current files where they are missing. */
    private fun writeFileObjects() = withGit { git ->
        val repository = git.repository
        val index = repository.readDirCache()
        repository.newObjectInserter().use { inserter ->
            for (i in 0 until index.entryCount) {
                // Adding a file again would not do: JGit skips one that did not change.
                val entry = index.getEntry(i)
                val file = File(dir, entry.pathString).toPath()
                if (repository.objectDatabase.has(entry.objectId) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue
                inserter.insert(Constants.OBJ_BLOB, Files.readAllBytes(file))
            }
            inserter.flush()
        }
    }

    /**
     * Makes sure that the branch is at a commit that can be read. Releases before 1.4.1 did not put
     * commits on the disk, so a power cut could damage the last one, and none can be made after it.
     *
     * The branch then goes back to the newest commit in git's log that can be read. The data files
     * are not touched: what they have and that commit does not is simply not committed yet. When
     * no commit can be read and the log has them all, the next commit starts a new history.
     *
     * No history is deleted: damaged objects are moved aside and git's log keeps the id of every
     * commit. When it is stopped half way, the next start finds the same damage and goes on. Every
     * step opens the repository again, because JGit remembers which objects it has seen.
     */
    private fun mendBranch() {
        try {
            if (!hadCommits()) return
            setDamagedBranchAside()
            if (!headReads()) {
                setDamagedObjectsAside()
                // Most often it is a data file's object, and the file itself still has the content.
                runCatching { writeFileObjects() }
                if (!headReads()) goBack()
            }
            mendIndex()
        } catch (_: Exception) {
            // As in mendObjects.
        }
    }

    private fun headReads(): Boolean = withGit { git ->
        val head: ObjectId? = git.repository.resolve("HEAD")
        head != null && readsCompletely(git.repository, head)
    }

    /** Empties a branch file that does not hold a commit id. JGit cannot replace it as it is. */
    private fun setDamagedBranchAside() {
        val branch = File(dir, ".git/$MAIN_REF")
        val text = if (branch.isFile) branch.readText().trim() else return
        if (branch.length() == 0L || ObjectId.isId(text)) return
        if (text.isNotEmpty()) branch.copyTo(File(dir, ".git/damaged-branch-${Instant.now().epochSecond}"), overwrite = true)
        branch.writeText("")
    }

    /** Moves object files that cannot be read to `.git/damaged-objects`: JGit never writes over one. */
    private fun setDamagedObjectsAside() {
        val damaged = withGit { git ->
            looseObjects().filter { file ->
                if (!OBJECT_FILE.matches(file.name)) return@filter false
                try {
                    git.repository.open(ObjectId.fromString(file.parentFile!!.name + file.name)).bytes
                    false
                } catch (e: Exception) {
                    if (!isDamage(e)) throw e
                    true
                }
            }
        }
        val folder = File(dir, ".git/damaged-objects")
        for (file in damaged) {
            Files.createDirectories(folder.toPath())
            Files.move(file.toPath(), File(folder, "${file.parentFile!!.name}${file.name}-${Instant.now().epochSecond}").toPath())
        }
    }

    /** Moves the branch away from a commit that cannot be read, as [mendBranch] says. */
    private fun goBack() {
        val logged = loggedCommits(dir)
        val head: ObjectId? = withGit { it.repository.resolve("HEAD") }
        val base = withGit { git -> logged.firstOrNull { readsCompletely(git.repository, it) } }
        if (base == null && !(logIsWhole() && (head == null || head in logged))) return
        // It can name objects that are gone. First, so that a stop in between leaves none, which
        // mendIndex sees.
        File(dir, ".git/index").delete()
        val branch = File(dir, ".git/$MAIN_REF")
        if (base == null) {
            branch.delete()
        } else {
            // A line that was cut off must not swallow the one that is added now.
            val log = File(dir, ".git/logs/$MAIN_REF")
            if (logLines(dir).last().isNotEmpty()) log.appendText("\n")
            withGit { git ->
                val update = git.repository.updateRef(MAIN_REF)
                update.setNewObjectId(base)
                update.setRefLogMessage(PUT_BACK, false)
                update.forceUpdate()
            }
        }
        syncFolder(branch)
    }

    /** Whether git's log begins with the very first commit and no line of it is damaged. */
    private fun logIsWhole(): Boolean {
        val lines = logLines(dir)
        return lines.size > 1 && lines.last().isEmpty() && lines.dropLast(1).all { LOG_LINE.matches(it) } &&
            lines.first().startsWith(ObjectId.zeroId().name) && FIRST_COMMIT in lines.first()
    }

    /** Sets a config file aside that git cannot read. [syncCommits] writes a new one; it holds nothing of the user's. */
    private fun mendConfig() {
        if (!cannotBeOpened()) return
        val config = File(dir, ".git/config")
        val damaged = File(dir, ".git/damaged-config")
        if (!config.renameTo(damaged)) return
        if (cannotBeOpened()) damaged.renameTo(config)
    }

    /** Makes the index from the last commit when it is gone or cannot be read. */
    private fun mendIndex() {
        val index = File(dir, ".git/index")
        if (index.isFile && runCatching { withGit { it.repository.readDirCache() } }.isSuccess) return
        index.delete()
        withGit { git ->
            if (git.repository.resolve("HEAD") != null) git.reset().setMode(ResetCommand.ResetType.MIXED).call()
        }
    }

    private fun <T> withGit(block: (Git) -> T): T = Git.open(dir).use(block)

    /**
     * Makes git put every object and branch update on the disk before it goes on, so a phone that
     * loses power keeps its commits. JGit does not do that unless the repository's config says so.
     * Also switches git's own clean-up off, which can start after a fetch: [packHistory] is there for that.
     */
    private fun syncCommits(folder: File) {
        try {
            Git.open(folder).use { git ->
                val config = git.repository.config
                val missing = SYNC_SETTINGS.filter { !config.getBoolean("core", it, false) }
                val cleansUp = CLEAN_UP_SETTINGS.filter { config.getInt("gc", it, 1) != 0 }
                if (missing.isEmpty() && cleansUp.isEmpty()) return
                missing.forEach { config.setBoolean("core", null, it, true) }
                cleansUp.forEach { config.setInt("gc", null, it, 0) }
                config.save()
            }
            val saved = File(folder, ".git/config")
            FileChannel.open(saved.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
            syncFolder(saved)
        } catch (_: Exception) {
            // Commits still work without it. The next start tries again.
        }
    }

    /** The folders [adoptRemote] moved aside, by the number in their name. */
    private fun replacedFolders(): Map<Long, File> {
        val prefix = "${dir.name}-replaced-"
        return dir.absoluteFile.parentFile?.listFiles().orEmpty().mapNotNull { folder ->
            if (!folder.name.startsWith(prefix)) return@mapNotNull null
            folder.name.removePrefix(prefix).toLongOrNull()?.let { it to folder }
        }.toMap()
    }

    /**
     * Deletes the `<dir name>-incoming-<number>` folders left by a restore that was stopped half
     * way. They only ever hold a clone of the remote, never data that exists nowhere else.
     */
    private fun removeLeftoverClones() {
        val name = Regex(Regex.escape(dir.name) + "-incoming-[0-9]+")
        dir.absoluteFile.parentFile?.listFiles { f -> name.matches(f.name) }.orEmpty()
            .filter { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
            .forEach { deleteTree(it) }
    }

    /**
     * Deletes [folder] without following links, so nothing outside it can be reached. Kotlin's
     * deleteRecursively does follow them, and a remote can hold a link to this repository.
     */
    private fun deleteTree(folder: File) {
        // JGit locks a file for a moment after a fetch, in the background. When that comes or goes
        // in the middle of this, some of the folder is left.
        repeat(5) { attempt ->
            if (!Files.exists(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return
            if (attempt > 0) Thread.sleep(20L * attempt)
            try {
                Files.walk(folder.toPath()).use { all ->
                    all.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            } catch (_: java.io.IOException) {
                // Only disk space is at stake. The next start tries again.
            } catch (_: java.io.UncheckedIOException) {
            }
        }
    }

    /** True when the repository has at least one commit. */
    @Synchronized
    fun hasCommits(): Boolean =
        isRepo() && Git.open(dir).use { it.repository.resolve("HEAD") != null }

    /** True when there is a repository folder that git cannot open, so nothing is known about its commits. */
    fun cannotBeOpened(): Boolean = isRepo() && try {
        Git.open(dir).close()
        false
    } catch (_: RepositoryNotFoundException) {
        true
    } catch (_: IllegalArgumentException) {
        true // JGit's answer to a config file it cannot read.
    } catch (e: java.io.IOException) {
        e.cause is ConfigInvalidException
    }

    /**
     * True when there was a commit at some time. Without a [headId] it can no longer be read, so
     * this is not a new phone.
     */
    fun hadCommits(): Boolean = hadCommits(dir)

    /** The id of the commit HEAD points to, or null when there are no commits. */
    @Synchronized
    fun headId(): String? =
        if (!isRepo()) null else Git.open(dir).use { it.repository.resolve("HEAD")?.name }

    /**
     * Makes the repository smaller when many changes were made since the last time (see
     * [HistoryPacker]). Can take a while, so not before the app is in use. A commit can go on
     * meanwhile, a push or a restore waits.
     */
    fun packHistory(enough: Int = HistoryPacker.ENOUGH) {
        while (synchronized(networkLock) { isRepo() && HistoryPacker.pack(dir, enough) }) Unit
    }

    /** Reads a file from the working tree as UTF-8 (see [decode]), or returns null when it does not
     * exist. Throws IOException when the path exists but is not a readable file. */
    fun readFile(path: String): String? {
        val file = File(dir, path)
        if (file.isDirectory) throw java.io.IOException("$path is not a file")
        return try {
            decode(Files.readAllBytes(file.toPath()))
        } catch (_: NoSuchFileException) {
            val old = if (dir.exists()) null else replacedFolders().maxByOrNull { it.key }?.value
            if (old != null) throw java.io.IOException("${old.name} could not be put back")
            null
        }
    }

    /**
     * Hands [visit] the committed versions of a file, newest first, until it returns false. The
     * first is the one in the last commit, with a null text when it is not in there. After it come
     * the different versions of earlier commits, each with the time of the newest commit that has
     * it. Commits are read one by one, so one that cannot be read only matters when it is reached.
     * A version whose own content cannot be read is an empty text, and older ones follow.
     * Without commits [visit] is not called.
     *
     * When [init] went back from damaged commits and none was made since, those come first. What
     * cannot be read of them is an empty text.
     *
     * @throws DamagedHistoryException when it comes to a commit that cannot be read, or to the end
     *   and there were versions or commits it could not read.
     */
    @Synchronized
    fun visitVersions(path: String, visit: (SavedVersion) -> Boolean) {
        if (isRepo()) visitVersions(dir, path, visit)
    }

    private fun visitVersions(folder: File, path: String, visit: (SavedVersion) -> Boolean) {
        try {
            readVersions(folder, path, visit)
        } catch (e: Exception) {
            // Repairs.plan stops visiting with an exception of its own.
            if (e is GymLogFormatException || e is DamagedHistoryException) throw e
            throw if (isDamage(e) || (folder == dir && cannotBeOpened())) DamagedHistoryException(e) else e
        }
    }

    private fun readVersions(folder: File, path: String, visit: (SavedVersion) -> Boolean) {
        Git.open(folder).use { git ->
            val repository = git.repository
            val head: ObjectId? = repository.resolve("HEAD")
            if (head == null) {
                if (hadCommits(folder)) throw DamagedHistoryException()
                return
            }
            RevWalk(repository).use { walk ->
                fun idIn(commit: RevCommit): ObjectId? =
                    TreeWalk.forPath(repository, path, commit.tree)?.use { it.getObjectId(0) }
                fun textOf(id: ObjectId?): String? = id?.let { decode(repository.open(it).bytes) }

                var commit = walk.parseCommit(head)
                val logged = loggedCommits(folder)
                val visited = HashSet<ObjectId>()
                // A line that was cut off can name a commit that is in no other line.
                val hasCutLine = logLines(folder).any { it.isNotEmpty() && !LOG_LINE.matches(it) }
                val wentBack = logLines(folder).lastOrNull { it.isNotEmpty() }?.endsWith(PUT_BACK) == true
                if (wentBack && hasCutLine && !visit(SavedVersion("", timeOf(commit)))) return
                for (id in if (wentBack) logged.takeWhile { it != head } else emptyList()) {
                    val saved = try {
                        val lost = walk.parseCommit(id)
                        SavedVersion(textOf(idIn(lost)), timeOf(lost))
                    } catch (e: java.io.IOException) {
                        if (!isDamage(e)) throw e
                        null
                    }
                    if (saved != null) visited.add(id)
                    if (!visit(saved ?: SavedVersion("", timeOf(commit)))) return
                }
                val seen = HashSet<ObjectId>()
                var isFirst = true
                var hasDamaged = false
                while (true) {
                    visited.add(commit)
                    val id = idIn(commit)
                    val isNew = id != null && seen.add(id)
                    if (isFirst || isNew) {
                        // The version before it may be good, so this one is only told as damaged.
                        val text = try {
                            textOf(id)
                        } catch (e: java.io.IOException) {
                            if (!isDamage(e)) throw e
                            hasDamaged = true
                            ""
                        }
                        if (!visit(SavedVersion(text, timeOf(commit)))) return
                    }
                    isFirst = false
                    // The app's own history is a single line. Of a merge made by hand, the first
                    // parent is the line it was made on.
                    if (commit.parentCount == 0) break
                    commit = walk.parseCommit(commit.getParent(0))
                }
                if (hasDamaged || hasCutLine || logged.any { it !in visited }) throw DamagedHistoryException()
            }
        }
    }

    /**
     * Copies a file of the working tree, byte for byte, to a new name in the folder
     * `<dir name>-unreadable` next to the repository, where nothing is ever committed, pushed or
     * deleted (but for [asideNote]). A file that is already there with the same content is not copied again.
     */
    fun keepAside(path: String): File {
        val source = File(dir, path)
        val folder = asideFolder
        Files.createDirectories(folder.toPath())
        val bytes = Files.readAllBytes(source.toPath())
        val prefix = source.nameWithoutExtension + "-"
        folder.listFiles().orEmpty()
            .firstOrNull { it.name.startsWith(prefix) && it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }
            ?.let { return it }
        val stamp = Instant.now().epochSecond
        val target = generateSequence(1) { it + 1 }
            .map { File(folder, prefix + stamp + (if (it == 1) "" else "-$it") + "." + source.extension) }
            .first { !it.exists() }
        try {
            FileOutputStream(target).use {
                it.write(bytes)
                it.fd.sync()
            }
        } catch (e: java.io.IOException) {
            target.delete() // Half a copy (a full disk). The file itself is still in its place.
            throw e
        }
        syncFolder(target)
        return target
    }

    /**
     * Writes a file in the working tree as UTF-8. The text goes to a temporary file first and is then
     * renamed over the target, so a reader never sees a half-written file. The text is on the disk
     * before the rename: a phone that loses power cannot end up with the new name on an empty file.
     * Nothing is committed.
     */
    fun writeFile(path: String, text: String) {
        replaceFile(File(dir, path), text)
    }

    /**
     * A text kept in the folder of [keepAside], outside the repository; null when there is none.
     * The app's note to itself about damaged files.
     */
    var asideNote: String?
        get() = try {
            decode(Files.readAllBytes(noteFile.toPath()))
        } catch (_: NoSuchFileException) {
            null
        }
        set(value) {
            if (value == null) Files.deleteIfExists(noteFile.toPath()) else replaceFile(noteFile, value)
        }

    private val asideFolder: File get() = File(dir.absoluteFile.parentFile, "${dir.name}-unreadable")
    private val noteFile: File get() = File(asideFolder, "note.txt")

    private fun replaceFile(target: File, text: String) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        // A link left there would be followed, and what it points to overwritten.
        Files.deleteIfExists(temp.toPath())
        FileOutputStream(temp).use {
            it.write(text.toByteArray(StandardCharsets.UTF_8))
            it.fd.sync()
        }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        syncFolder(target)
    }

    /** Puts the name of [file] on the disk, not only its content. */
    private fun syncFolder(file: File) = syncPath(file.absoluteFile.parentFile!!.toPath())

    /** Puts everything in [folder] on the disk, without following links. */
    private fun syncTree(folder: File) {
        try {
            Files.walk(folder.toPath()).use { all ->
                all.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) || Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                    .forEach { syncPath(it) }
            }
        } catch (_: java.io.IOException) {
            // As in syncPath.
        } catch (_: java.io.UncheckedIOException) {
        }
    }

    private fun syncPath(path: Path) {
        try {
            FileChannel.open(path, StandardOpenOption.READ).use { it.force(true) }
        } catch (_: Exception) {
            // Not every system can sync a folder. It then reaches the disk a little later.
        }
    }

    /**
     * Stages exactly [paths] and commits them as Gym Tracker at [time].
     *
     * @return the new commit id, or null when the staged tree equals HEAD (no commit is made).
     * @throws DamagedHistoryException when the last commit cannot be read.
     */
    @Synchronized
    fun commit(paths: List<String>, message: String, time: OffsetDateTime = OffsetDateTime.now()): String? {
        if (paths.isEmpty()) return null
        // Read first: on a damaged last commit nothing can be saved.
        val savedTree = try {
            withGit { git ->
                val head: ObjectId? = git.repository.resolve("HEAD")
                if (head == null) null else RevWalk(git.repository).use { it.parseCommit(head).tree.name }
            }
        } catch (e: Exception) {
            throw if (isDamage(e) || cannotBeOpened()) DamagedHistoryException(e) else e
        }
        // Mending it at the start can fail half way (a full disk). Without it, the commit would
        // leave out every file that is not in [paths].
        if (!File(dir, ".git/index").exists()) mendIndex()
        return Git.open(dir).use { git ->
            val tree = stage(git.repository, paths)
            if (tree.name == (savedTree ?: Constants.EMPTY_TREE_ID.name)) return@use null
            val identity = identity(time)
            val commit = git.commit().setMessage(message).setAuthor(identity).setCommitter(identity).call()
            syncNames(git.repository, commit)
            commit.name
        }
    }

    /**
     * Puts [paths] in git's index and returns the id of the tree it then holds. The files are always
     * taken, as plain files: "git add" leaves out what a .gitignore names or what is behind a link,
     * without a word, and the app would call it backed up. A file that is missing is left as it was.
     */
    private fun stage(repository: Repository, paths: List<String>): ObjectId = repository.newObjectInserter().use { inserter ->
        val index = repository.lockDirCache()
        try {
            val editor = index.editor()
            for (path in paths) {
                val file = File(dir, path)
                if (!file.isFile) continue
                // Before the content: a later change then never looks like an old one.
                val changedAt = Files.getLastModifiedTime(file.toPath()).toInstant()
                val bytes = Files.readAllBytes(file.toPath())
                val id = inserter.insert(Constants.OBJ_BLOB, bytes)
                editor.add(object : DirCacheEditor.PathEdit(path) {
                    override fun apply(entry: DirCacheEntry) {
                        entry.setFileMode(FileMode.REGULAR_FILE)
                        entry.setObjectId(id)
                        entry.setLength(bytes.size)
                        entry.setLastModified(changedAt)
                    }
                })
            }
            inserter.flush()
            if (!editor.commit()) throw java.io.IOException("git's index could not be written")
            val tree = index.writeTree(inserter)
            inserter.flush()
            tree
        } finally {
            index.unlock()
        }
    }

    /**
     * Puts the names of a new commit's files on the disk. JGit syncs their content (see
     * [syncCommits]) but not the folders they are in.
     */
    private fun syncNames(repository: Repository, id: ObjectId) {
        try {
            val objects = mutableSetOf(id)
            RevWalk(repository).use { walk ->
                val commit = walk.parseCommit(id)
                objects += commit.tree
                TreeWalk(repository).use { tree ->
                    tree.addTree(commit.tree)
                    if (commit.parentCount > 0) tree.addTree(walk.parseCommit(commit.getParent(0)).tree) else tree.addTree(EmptyTreeIterator())
                    tree.filter = TreeFilter.ANY_DIFF
                    while (tree.next()) {
                        objects += tree.getObjectId(0)
                        if (tree.isSubtree) tree.enterSubtree()
                    }
                }
            }
            val folder = File(repository.directory, "objects")
            objects.map { File(folder, it.name.take(2)) }.toSet().forEach { syncPath(it.toPath()) }
            syncPath(folder.toPath())
            syncPath(File(repository.directory, "refs/heads").toPath())
        } catch (_: Exception) {
            // The commit is made either way.
        }
    }

    /**
     * Fetches the remote's `main` and says how it relates to the local history.
     * Remote-tracking refs are updated by the fetch. Throws [RestoreRefusedException] when the
     * remote could only be restored but has no data for this app, so that is never offered, or when it
     * has branches but no `main`.
     */
    fun compareWithRemote(remote: Remote): RemoteState = synchronized(networkLock) { compare(remote) }

    private fun compare(remote: Remote): RemoteState =
        if (cannotBeOpened()) compareApart(null, History(null, emptySet(), isWhole = false), remote) else compareHere(remote)

    private fun compareHere(remote: Remote): RemoteState = Git.open(dir).use { git ->
        val local = History.of(git.repository, git.repository.resolve("HEAD"))
        if (!isWhole(git.repository, local)) return@use compareApart(git.repository, local, remote)
        try {
            compareFetched(git, local.head, fetchMain(git, remote))
        } catch (e: Exception) {
            // JGit cannot fetch when folders of a commit on this phone are gone, and it does not see
            // when an older part of what it fetched before is. A server that hangs up looks the
            // same, so look here before a restore is offered.
            if (!comesFromDamage(e)) throw e
            compareApart(git.repository, local, remote, isGood = !hasGap(git.repository))
        }
    }

    private fun compareFetched(git: Git, localId: ObjectId?, theirs: Fetched?): RemoteState {
        val remoteId = theirs?.main ?: return RemoteState.EMPTY
        if (localId == null) {
            checkHasData(git.repository, remoteId)
            return RemoteState.RESTORE_AVAILABLE
        }
        if (localId == remoteId) return RemoteState.IN_SYNC

        return RevWalk(git.repository).use { walk ->
            walk.revFilter = RevFilter.MERGE_BASE
            walk.markStart(walk.parseCommit(localId))
            walk.markStart(walk.parseCommit(remoteId))
            val base = walk.next()
            val state = when {
                base == null -> RemoteState.UNRELATED
                base == remoteId && !canBeSent(git.repository, localId, remoteId, theirs.heads) -> RemoteState.UNRELATED
                base == remoteId -> RemoteState.LOCAL_AHEAD
                base == localId -> RemoteState.REMOTE_AHEAD
                // A new repository would need the whole history, so only a restore is left.
                hasGap(git.repository) -> RemoteState.UNRELATED
                else -> RemoteState.DIVERGED
            }
            val restorable = state == RemoteState.UNRELATED || state == RemoteState.REMOTE_AHEAD || state == RemoteState.DIVERGED
            if (restorable) checkHasData(git.repository, remoteId)
            state
        }
    }

    /** False when a commit on this phone is damaged or [init] once had to go back from one. */
    private fun isWhole(repository: Repository, local: History): Boolean {
        if (local.head == null) return !hadCommits()
        return local.isWhole && readsCompletely(repository, local.head) && local.ids.containsAll(loggedCommits(dir)) &&
            logLines(dir).none { it.endsWith(PUT_BACK) }
    }

    /**
     * Whether everything can be read that a push of [head] needs, to a remote whose `main` is at
     * [main] and that also has [others]. True as well when the remote refuses such a push at once.
     *
     * This lets git pack what a push would send and throws it away. So it comes to the same damage as
     * the push, and not to older damage that the push never reads: git looks only a few commits past [main].
     *
     * What an earlier fetch brought can be damaged and hold a copy of something the phone has as well.
     * The first try then fails, and git no longer looks there as long as [repository] is open. So
     * this tries again until it fails in the same way twice, and the push has to use the same [repository].
     * With several damaged ones that never ends well. Reading the phone's own history does: git then goes
     * on to the copies that are good. So that decides, as it did before there was this check.
     */
    private fun canBeSent(repository: Repository, head: ObjectId, main: ObjectId?, others: Collection<ObjectId> = emptyList()): Boolean {
        HistoryPacker.neverCopyFromDamagedPacks(repository)
        val failures = HashSet<String>()
        while (true) {
            try {
                return packs(repository, head, main, others)
            } catch (e: java.io.IOException) {
                if (failures.add(e.toString()) && failures.size < 20) continue
                if (e is PackMismatchException) return !hasGap(repository)
                if (!comesFromDamage(e)) throw e
                return false
            }
        }
    }

    /** False when an earlier save is damaged that a repository without this phone's history would need. */
    fun canStartNewRemote(): Boolean = synchronized(networkLock) {
        Git.open(dir).use { git -> git.repository.resolve("HEAD")?.let { canBeSent(git.repository, it, null) } ?: true }
    }

    /** One try of [canBeSent]. Always true, or it throws what git came to. */
    private fun packs(repository: Repository, head: ObjectId, main: ObjectId?, others: Collection<ObjectId>): Boolean {
        val known = (others + listOfNotNull(main)).filter { repository.objectDatabase.has(it) }.toSet()
        if (main == null || (main in known && RevWalk(repository).use { it.isMergedInto(it.parseCommit(main), it.parseCommit(head)) })) {
            // As JGit's push does it, but nobody needs this to be small.
            val config = PackConfig(repository).apply { isDeltaCompress = false; compressionLevel = 0 }
            PackWriter(config, repository.newObjectReader()).use { pack ->
                pack.isIndexDisabled = true
                // A push uses these too, if git's own clean-up once made any. They let it pass some old damage.
                pack.isUseCachedPacks = true
                pack.isUseBitmaps = true
                pack.isThin = Transport.DEFAULT_PUSH_THIN
                pack.isReuseValidatingObjects = true
                pack.preparePack(NullProgressMonitor.INSTANCE, setOf(head), known)
                pack.writePack(NullProgressMonitor.INSTANCE, NullProgressMonitor.INSTANCE, NullOutputStream.INSTANCE)
            }
        }
        return true
    }

    /** What a fetch brought: the commit `main` is at and those all branches are at. */
    private class Fetched(val main: ObjectId, val heads: Set<ObjectId>)

    /** Fetches the branches of [remote], or returns null when it has none. */
    private fun fetchMain(git: Git, remote: Remote): Fetched? {
        val fetch = git.fetch()
            .setRemote(remote.url)
            .setRefSpecs(RefSpec("+refs/heads/*:refs/remotes/origin/*"))
            .setTimeout(TIMEOUT_SECONDS)
        remote.transport?.let { fetch.setTransportConfigCallback(it) }
        val result = fetch.call()
        val refs = result.advertisedRefs.filter { it.name.startsWith(Constants.R_HEADS) && it.objectId != null }
        refs.firstOrNull { it.name == MAIN_REF }?.let { main -> return Fetched(main.objectId, refs.mapTo(HashSet()) { it.objectId }) }
        // Pushing would start a second history next to one the user may think is lost.
        val others = refs.map { it.name.removePrefix(Constants.R_HEADS) }.sorted()
        if (others.isEmpty()) return null
        val names = others.take(3).joinToString() + if (others.size > 3) " and ${others.size - 3} more" else ""
        throw RestoreRefusedException(
            "This repository has no branch main, only $names, and this app only uses main. Nothing was changed. " +
                "If your backup is on another branch, rename that to main and connect again. Otherwise use an empty repository.",
        )
    }

    /**
     * [compare] for a damaged local history; [repository] is null when it cannot even be opened.
     * JGit cannot fetch into a damaged one, or leaves out what it
     * takes to be there, so this fetches into an empty repository and deletes it again. The two
     * histories may have parted only because of the damage. So unless one is known to be part of the
     * other they count as unrelated: then a restore is possible, and it keeps what is on the phone.
     */
    private fun compareApart(repository: Repository?, local: History, remote: Remote, isGood: Boolean = false): RemoteState {
        val folder = File(dir.absoluteFile.parentFile, "${dir.name}-incoming-${Instant.now().epochSecond}")
        deleteTree(folder)
        try {
            return Git.init().setDirectory(folder).setInitialBranch(BRANCH).call().use { git ->
                val theirs = fetchMain(git, remote) ?: return@use RemoteState.EMPTY
                val remoteId = theirs.main
                val state = when {
                    isGood && local.head == null -> RemoteState.RESTORE_AVAILABLE
                    repository == null || local.head == null || !readsCompletely(repository, local.head) -> RemoteState.UNRELATED
                    // Nothing is missing there, and only a restore makes the next push possible.
                    local.head == remoteId && !local.isWhole -> RemoteState.REMOTE_AHEAD
                    local.head == remoteId -> RemoteState.IN_SYNC
                    remoteId in local.ids && !canBeSent(repository, local.head, remoteId, theirs.heads) -> RemoteState.UNRELATED
                    remoteId in local.ids -> RemoteState.LOCAL_AHEAD
                    local.head in History.of(git.repository, remoteId).ids -> RemoteState.REMOTE_AHEAD
                    isGood && History.of(git.repository, remoteId).ids.any { it in local.ids } -> RemoteState.DIVERGED
                    else -> RemoteState.UNRELATED
                }
                val restorable = state != RemoteState.IN_SYNC && state != RemoteState.LOCAL_AHEAD
                if (restorable) checkHasData(git.repository, remoteId)
                state
            }
        } finally {
            deleteTree(folder)
        }
    }

    /** The [ids] of [head] and the commits before it. [isWhole] is false when one of them cannot be read. */
    private class History(val head: ObjectId?, val ids: Set<ObjectId>, val isWhole: Boolean) {
        companion object {
            fun of(repository: Repository, head: ObjectId?): History {
                val ids = HashSet<ObjectId>()
                var isWhole = true
                val left = ArrayDeque(listOfNotNull(head))
                RevWalk(repository).use { walk ->
                    while (left.isNotEmpty()) {
                        val id = left.removeFirst()
                        if (id in ids) continue
                        try {
                            left.addAll(walk.parseCommit(id).parents.asList())
                            ids.add(id)
                        } catch (e: java.io.IOException) {
                            if (!isDamage(e)) throw e
                            isWhole = false
                        }
                    }
                }
                return History(head, ids, isWhole)
            }
        }
    }

    /**
     * Pushes local `main` to the remote's `main`. Never forced: a remote that has moved on is
     * refused and left unchanged. Transport failures throw.
     *
     * JGit finds a damaged save only while it sends, and then waits minutes for an answer. So this
     * first asks the remote what it has, every time: it can have been emptied since the last push.
     */
    fun push(remote: Remote): PushResult = synchronized(networkLock) { pushLocked(remote) }

    private fun pushLocked(remote: Remote): PushResult = Git.open(dir).use { git ->
        val head: ObjectId? = git.repository.resolve("HEAD")
        val refs = refsForPush(git.repository, remote)
        val theirs = refs[MAIN_REF]?.objectId
        if (head != null && theirs == head) return@use PushResult.UpToDate
        if (head != null && !canBeSent(git.repository, head, theirs, refs.values.mapNotNull { it.objectId })) {
            return@use PushResult.Rejected("an earlier save cannot be read", remoteMovedOn = false, hasGap = true)
        }
        val push = git.push()
            .setRemote(remote.url)
            .setRefSpecs(RefSpec("refs/heads/main:refs/heads/main"))
            .setTimeout(TIMEOUT_SECONDS)
        remote.transport?.let { push.setTransportConfigCallback(it) }
        val results = try {
            push.call().toList()
        } catch (e: Exception) {
            // Something of the phone's own history is missing, so it cannot be sent anywhere.
            val missing = generateSequence<Throwable>(e) { it.cause }.take(12)
                .firstOrNull { it is MissingObjectException || it is CorruptObjectException } ?: throw e
            return@use PushResult.Rejected(missing.message.orEmpty(), remoteMovedOn = false, hasGap = true)
        }
        val updates = results.flatMap { it.remoteUpdates }
        val refused = updates.firstOrNull {
            it.status != RemoteRefUpdate.Status.OK && it.status != RemoteRefUpdate.Status.UP_TO_DATE
        }
        when {
            refused != null -> {
                val movedOn = refused.status == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD ||
                    refused.status == RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED
                val remoteId = results.firstNotNullOfOrNull { it.getAdvertisedRef(MAIN_REF)?.objectId }
                // With a gap JGit cannot see that the remote's commit is one of the phone's.
                val hasGap = movedOn && !History.of(git.repository, git.repository.resolve("HEAD")).isWhole
                PushResult.Rejected(
                    reason = refused.message?.takeIf { it.isNotBlank() } ?: refused.status.name,
                    remoteMovedOn = movedOn,
                    damagedHere = movedOn && !hasGap && remoteId != null && remoteId in loggedCommits(dir),
                    hasGap = hasGap,
                )
            }
            updates.any { it.status == RemoteRefUpdate.Status.OK } -> PushResult.Ok
            else -> PushResult.UpToDate
        }
    }

    /**
     * Replaces the local repository with a clone of the remote's `main`.
     *
     * The clone is made in a temporary sibling folder first. Only when it has succeeded is the
     * current folder swapped out, so a failed download leaves the local repository untouched.
     * The same goes for a backup this version of the app cannot read: [RestoreRefusedException].
     * A local folder that holds commits or any data file is never deleted: it is moved to a sibling named
     * `<dir name>-replaced-<number>` (epoch seconds, or higher) and that folder is returned. Null means there was
     * nothing worth keeping.
     *
     * With [mustContainLocal] it is also refused unless the backup's history has everything on this
     * phone. A backup without data is only accepted on a phone without commits, and never one that
     * only has files of another version of the app.
     *
     * The new repository carries [mark], an id for this one restore: [wasReplaced] looks for it.
     */
    fun adoptRemote(remote: Remote, mustContainLocal: Boolean = false, mark: String? = null): File? =
        synchronized(networkLock) { synchronized(this) { adopt(remote, mustContainLocal, mark) } }

    private fun adopt(remote: Remote, mustContainLocal: Boolean, mark: String?): File? = replaceWith(mark) { incoming ->
        val clone = Git.cloneRepository()
            .setURI(remote.url)
            .setDirectory(incoming)
            .setBranch(BRANCH)
            .setTimeout(TIMEOUT_SECONDS)
        remote.transport?.let { clone.setTransportConfigCallback(it) }
        clone.call().close()
        checkClone(incoming, mustContainLocal)
    }

    /**
     * Replaces the local repository with a new one that has the present data files as its only
     * commit: the way out when an earlier commit is damaged and no remote can take the history. The
     * old folder is kept as [adoptRemote] keeps it, and [mark] is the same as there. Throws
     * [RestoreRefusedException] when a data file cannot be read.
     */
    fun startNewHistory(mark: String? = null): File? = synchronized(networkLock) {
        synchronized(this) {
            val files = GymLogFiles.ALL.associateWith { readFile(it) }
            try {
                GymLogFiles.read(files)
            } catch (e: GymLogFormatException) {
                throw RestoreRefusedException("The list on this phone cannot be read (${e.message}). Nothing was replaced.")
            }
            replaceWith(mark) { incoming ->
                val fresh = GitStore(incoming)
                fresh.init()
                fresh.commit(copyFiles(GymLogFiles.ALL, GymLogFiles.LEGACY, fresh), "Start a new history")
            }
        }
    }

    /**
     * Copies those of [data] and [others] that are files to [other], byte for byte, and returns which
     * ones. An early release could restore a link in place of a file. For [data] its content is copied,
     * because the app has read it as such. Of the [others] nothing is known, so no link is followed.
     */
    private fun copyFiles(data: List<String>, others: List<String>, other: GitStore): List<String> = (data + others).distinct().filter { path ->
        val source = File(dir, path).toPath()
        val isFile = if (path in data) Files.isRegularFile(source) else Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
        isFile.also {
            if (isFile) File(other.dir, path).also { it.parentFile!!.mkdirs() }.let { Files.copy(source, it.toPath()) }
        }
    }

    /** Lets [make] fill a new folder next to [dir], then puts that in the place of [dir]. */
    private fun replaceWith(mark: String?, make: (File) -> Unit): File? {
        val parent = dir.absoluteFile.parentFile
        // Above every earlier number, also when the clock was set back: init takes the highest.
        val stamp = maxOf(Instant.now().epochSecond, (replacedFolders().keys.maxOrNull() ?: 0L) + 1)
        val incoming = File(parent, "${dir.name}-incoming-$stamp")
        deleteTree(incoming)
        try {
            make(incoming)
            if (mark != null) replaceFile(File(incoming, RESTORE_MARK), mark)
            syncCommits(incoming)
            syncTree(incoming)
        } catch (e: Exception) {
            deleteTree(incoming)
            throw e
        }

        var replaced: File? = null
        if (dir.exists()) {
            val worthKeeping = cannotBeOpened() || hasCommits() || hadCommits() || dir.listFiles().orEmpty().any { it.name != ".git" }
            if (worthKeeping) {
                val aside = File(parent, "${dir.name}-replaced-$stamp")
                if (!dir.renameTo(aside)) {
                    deleteTree(incoming)
                    error("Could not move ${dir.path} aside")
                }
                replaced = aside
            } else {
                deleteTree(dir)
            }
        }
        if (!incoming.renameTo(dir)) {
            // Put the old repository back so nothing is lost, then report the failure.
            replaced?.let { deleteTree(dir); it.renameTo(dir) }
            deleteTree(incoming)
            error("Could not move the restored repository into place")
        }
        syncFolder(dir)
        return replaced
    }

    /**
     * Whether the restore with [mark] has put its repository in place of the one that was at
     * [headBefore], whatever was committed or mended since. Null while there is no repository. The
     * history does not say it: the backup can have the whole history of the phone, and the other way round.
     *
     * Releases before this one left no mark ([mark] is then null). Git's log says it for them: it never
     * leaves the phone, so the log of a restored repository begins with the clone and does not have
     * [headBefore]. In doubt the answer is false, and backups go on to the address they went to.
     */
    @Synchronized
    fun wasReplaced(mark: String?, headBefore: String?): Boolean? {
        if (!isRepo()) return null
        val file = File(dir, RESTORE_MARK)
        val found = if (file.isFile) file.readText() else null
        // A mark that cannot be read says that there was a restore, but not which one.
        if (mark != null && (found == null || MARK.matches(found))) return found == mark
        val lines = logLines(dir).filter { it.isNotEmpty() }
        val first = lines.firstOrNull() ?: return false
        if (lines.any { !LOG_LINE.matches(it) || (headBefore != null && headBefore in it.take(81)) }) return false
        return first.startsWith(ObjectId.zeroId().name) && FIRST_COMMIT !in first
    }

    /**
     * Throws [RestoreRefusedException] when [commit] has nothing to restore: files of another
     * version of the app, no data at all while this phone has commits, or only files the list is
     * not read from while this phone has a list.
     */
    private fun checkHasData(repository: Repository, commit: ObjectId) {
        val paths = dataPaths(repository, commit)
        val list = listOf(GymLogFiles.EXERCISES, GymLogFiles.ENTRIES)
        if (paths.none { it in list } && paths.any { it in GymLogFiles.ALL } && phoneHas(list, ifUnreadable = false)) {
            throw RestoreRefusedException(NO_LIST)
        }
        if (paths.any { it in GymLogFiles.ALL }) return
        // First, because another version keeps some files where the earlier releases of this one did.
        if (paths.any { it in OTHER_VERSION }) throw RestoreRefusedException(CANNOT_READ)
        if (paths.isNotEmpty() && phoneHas(GymLogFiles.ALL, ifUnreadable = true)) throw RestoreRefusedException(CANNOT_READ)
        if (paths.isEmpty() && (cannotBeOpened() || hasCommits() || hadCommits())) throw RestoreRefusedException(NO_DATA)
    }

    /** The data files in [commit], also those of earlier releases and of another version of the app. */
    private fun dataPaths(repository: Repository, commit: ObjectId): List<String> = RevWalk(repository).use { walk ->
        val tree = walk.parseCommit(commit).tree
        (GymLogFiles.ALL + GymLogFiles.LEGACY + OTHER_VERSION).filter { TreeWalk.forPath(repository, it, tree)?.use { true } ?: false }
    }

    /** Whether the last commit has one of [files]; [ifUnreadable] when that cannot be read. */
    private fun phoneHas(files: List<String>, ifUnreadable: Boolean): Boolean {
        if (!isRepo()) return false
        if (cannotBeOpened()) return ifUnreadable
        return withGit { git ->
            val head: ObjectId? = git.repository.resolve("HEAD")
            try {
                if (head == null) hadCommits() && ifUnreadable else dataPaths(git.repository, head).any { it in files }
            } catch (e: java.io.IOException) {
                if (!isDamage(e)) throw e
                ifUnreadable
            }
        }
    }

    /** Throws [RestoreRefusedException] unless the history of [folder], a clone, has all of this phone's data. */
    private fun checkContainsLocal(folder: File) {
        val local = Git.open(dir).use { git ->
            val status = git.status().call()
            // A damaged or missing file is no change: it may be the reason for the restore.
            // One from a newer version is not damaged, only unknown here.
            val changed = (status.uncommittedChanges + status.untracked).filter { it in GymLogFiles.ALL }
            val hasChanges = changed.any { path ->
                val text = readFile(path) ?: return@any false
                Repairs.usable(path, text) != null || GymLogFiles.problem(path, text)?.newer == true
            }
            if (hasChanges) {
                throw RestoreRefusedException("This phone has changes that are not saved yet. Nothing was replaced.")
            }
            git.repository.resolve("HEAD")
        } ?: return
        val contained = Git.open(folder).use { git ->
            git.repository.objectDatabase.has(local) && RevWalk(git.repository).use { walk ->
                walk.isMergedInto(walk.parseCommit(local), walk.parseCommit(git.repository.resolve("HEAD")))
            }
        }
        if (!contained) throw RestoreRefusedException("This phone has changes the backup does not have. Nothing was replaced.")
    }

    /** Throws [RestoreRefusedException] unless [folder] holds a clone whose data files can be read or put back. */
    private fun checkClone(folder: File, mustContainLocal: Boolean) {
        fun lastSaved(path: String): String? {
            var text: String? = null
            visitVersions(folder, path) { text = it.text; false }
            return text
        }
        try {
            if (Git.open(folder).use { it.repository.resolve("HEAD") } == null) {
                throw RestoreRefusedException("The backup is empty. Nothing was replaced.")
            }
            val files = GymLogFiles.ALL.associateWith { lastSaved(it) }
            Repairs.checkBackup(files) { path, visit -> visitVersions(folder, path, visit) }
        } catch (e: GymLogFormatException) {
            throw RestoreRefusedException("The backup cannot be read (${e.message}). Nothing was replaced.")
        }
        Git.open(folder).use { checkHasData(it.repository, it.repository.resolve("HEAD")) }
        // The app reads and writes through a link or a folder in their place, or not at all.
        val data = File(folder, GymLogFiles.DIR).toPath()
        val odd = when {
            Files.exists(data, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS) -> GymLogFiles.DIR
            else -> (GymLogFiles.ALL + GymLogFiles.LEGACY).flatMap { listOf(it, "$it.tmp") }.firstOrNull {
                val path = File(folder, it).toPath()
                Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            }
        }
        if (odd != null) {
            val kind = if (odd == GymLogFiles.DIR) "folder" else "file"
            throw RestoreRefusedException("The backup cannot be read ($odd is not a plain $kind). Nothing was replaced.")
        }
        try {
            val files = GymLogFiles.ALL.associateWith { lastSaved(it) }
            Repairs.checkComplete(files) { path, visit -> visitVersions(folder, path, visit) }
        } catch (e: GymLogFormatException) {
            throw RestoreRefusedException("The backup is not complete (${e.message}). " +
                "Nothing was replaced. To back up this phone, use an empty repository.")
        }
        if (mustContainLocal) checkContainsLocal(folder)
    }

    /** Whether the repository folder is there. Without it [headId] is null as well. */
    fun isRepo(): Boolean = File(dir, ".git").isDirectory

    companion object {
        private val OBJECT_FOLDER = Regex("[0-9a-f]{2}")
        private val OBJECT_FILE = Regex("[0-9a-f]{38}")

        /** A line of git's log: the old and the new commit, who, when and usually why. */
        private val LOG_LINE = Regex("[0-9a-f]{40} [0-9a-f]{40} .* [+-][0-9]{4}(\t.*)?", RegexOption.DOT_MATCHES_ALL)

        /** In the log line of the first commit of a history that began on this phone. */
        private const val FIRST_COMMIT = "\tcommit (initial)"

        /** The file with the id of the restore that made a repository. Git does not know it, so it is never sent. */
        private const val RESTORE_MARK = ".git/gym-tracker-restore"
        private val MARK = Regex("[0-9a-f-]{36}")

        /** Ends the log line of a branch that [init] moved back to a commit that can be read. */
        private const val PUT_BACK = "put back after a power cut"

        private fun hadCommits(folder: File): Boolean =
            File(folder, ".git/$MAIN_REF").exists() || File(folder, ".git/logs/$MAIN_REF").exists()

        /** Git's log of the branch. The last line is empty when the one before it is complete. */
        private fun logLines(folder: File): List<String> {
            val log = File(folder, ".git/logs/$MAIN_REF")
            return if (log.isFile) log.readText().split('\n') else emptyList()
        }

        /** The commits the branch was ever at, newest first, from git's log. */
        private fun loggedCommits(folder: File): List<ObjectId> =
            logLines(folder).asReversed().filter { LOG_LINE.matches(it) }
                // Going back is no new commit, and the one it went back from may be known from here only.
                .map { if (it.endsWith(PUT_BACK)) it.take(40) else it.substring(41, 81) }
                .distinct().map { ObjectId.fromString(it) }.filter { it != ObjectId.zeroId() }

        /**
         * Whether the commit, its folders and its data files can be read. Only damage counts: any
         * other failure to read, such as too many open files, is thrown.
         */
        private fun readsCompletely(repository: Repository, commitId: ObjectId): Boolean = try {
            val commit = RevWalk(repository).use { it.parseCommit(commitId) }
            TreeWalk(repository).use { tree ->
                tree.addTree(commit.tree)
                tree.isRecursive = true
                while (tree.next()) {
                    if (tree.pathString in GymLogFiles.ALL) repository.open(tree.getObjectId(0)).bytes
                }
            }
            true
        } catch (e: Exception) {
            if (!isDamage(e)) throw e
            false
        }

        /** Whether a commit from HEAD back to the first one cannot be read with its data files. */
        private fun hasGap(repository: Repository): Boolean {
            var id: ObjectId = repository.resolve("HEAD") ?: return false
            RevWalk(repository).use { walk ->
                while (true) {
                    if (!readsCompletely(repository, id)) return true
                    // This app only makes commits with one parent.
                    id = walk.parseCommit(id).parents.firstOrNull() ?: return false
                }
            }
        }

        /**
         * The branches of [remote]. Asked for as a push does, so when there is nothing to send this
         * one login has also found out whether the phone's key may still write.
         */
        private fun refsForPush(repository: Repository, remote: Remote): Map<String, Ref> =
            Transport.open(repository, remote.url, Transport.Operation.PUSH).use { transport ->
                transport.timeout = TIMEOUT_SECONDS
                remote.transport?.configure(transport)
                transport.openPush().use { it.refsMap }
            }

        /** Whether [e] says that an object is missing or damaged, not just that reading failed. */
        private fun isDamage(e: Exception): Boolean =
            e is MissingObjectException || e is CorruptObjectException || e is IncorrectObjectTypeException ||
                e is EOFException || e is ZipException

        /** Whether damage is behind [e]. A server that hangs up looks the same. */
        private fun comesFromDamage(e: Exception): Boolean =
            generateSequence<Throwable>(e) { it.cause }.take(12).any { it is Exception && isDamage(it) }

        /**
         * [bytes] as UTF-8. Bytes that are not valid UTF-8 become U+FFFD, and the text then also
         * ends with [Repairs.BAD_BYTES]. No data file ends like that, so it is seen to be damaged.
         */
        private fun decode(bytes: ByteArray): String = try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, StandardCharsets.UTF_8) + Repairs.BAD_BYTES
        }

        private const val NO_DATA = "This repository has no Gym Tracker data. Nothing was replaced. " +
            "To back up there, use an empty repository."
        private const val CANNOT_READ = "This repository has files this version of the app cannot read. " +
            "Nothing was replaced. To back up this phone, use an empty repository."

        private const val NO_LIST = "This repository has no exercises and no weights. Nothing was replaced. " +
            "To back up this phone, use an empty repository."

        /** Files of another version of the app. */
        private val OTHER_VERSION = listOf("entries.json", "exercises.json")
        private val SYNC_SETTINGS = listOf("fsyncObjectFiles", "fsyncRefFiles")
        private val CLEAN_UP_SETTINGS = listOf("auto", "autoPackLimit")

        private fun timeOf(commit: RevCommit): OffsetDateTime {
            val ident = commit.committerIdent
            return OffsetDateTime.ofInstant(ident.whenAsInstant, ident.zoneOffset)
        }

        private fun identity(time: OffsetDateTime) =
            PersonIdent(AUTHOR_NAME, AUTHOR_EMAIL, time.toInstant(), time.offset)

    }
}
