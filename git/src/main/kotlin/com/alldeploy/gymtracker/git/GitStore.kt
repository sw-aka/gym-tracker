package com.alldeploy.gymtracker.git

import com.alldeploy.gymtracker.core.GymLogFiles
import com.alldeploy.gymtracker.core.GymLogFormatException
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.OffsetDateTime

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

/** Outcome of [GitStore.push]. */
sealed interface PushResult {
    /** The remote accepted new commits. */
    data object Ok : PushResult

    /** The remote already had the local commit. */
    data object UpToDate : PushResult

    /**
     * The remote refused the update; nothing was changed there. [remoteMovedOn] is true when it has
     * commits the phone does not have; otherwise [reason] is what the server said.
     */
    data class Rejected(val reason: String, val remoteMovedOn: Boolean) : PushResult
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

    /** Creates the repository with branch `main` if it does not exist yet. Calling it again does nothing. */
    @Synchronized
    fun init() {
        // A restore interrupted between its two renames leaves no repository folder at all. The
        // old one is still next door: put it back rather than start empty.
        if (!dir.exists()) {
            dir.absoluteFile.parentFile?.listFiles { f -> f.name.startsWith("${dir.name}-replaced-") }
                ?.maxByOrNull { it.name }
                ?.renameTo(dir)
        }
        // A process killed in the middle of a commit leaves this lock behind and every later
        // commit would fail. Only this app uses the repository and init runs before anything
        // else, so a lock found here is always stale.
        for (lock in listOf("index.lock", "config.lock", "HEAD.lock", "refs/heads/$BRANCH.lock")) {
            File(dir, ".git/$lock").delete()
        }
        if (!isRepo()) {
            dir.mkdirs()
            Git.init().setDirectory(dir).setInitialBranch(BRANCH).call().close()
        }
        syncCommits()
    }

    /** Makes git put each commit on the disk before it goes on, so a phone that loses power keeps it. */
    private fun syncCommits() {
        try {
            Git.open(dir).use { git ->
                val config = git.repository.config
                val missing = listOf("fsyncObjectFiles", "fsyncRefFiles").filter { !config.getBoolean("core", it, false) }
                if (missing.isEmpty()) return
                missing.forEach { config.setBoolean("core", null, it, true) }
                config.save()
                // JGit does not wait for the disk here, and without this file nothing works.
                RandomAccessFile(File(dir, ".git/config"), "rw").use { it.fd.sync() }
            }
        } catch (_: Exception) {
            // Commits still work without it. The next start tries again.
        }
    }

    /** True when the repository has at least one commit. */
    @Synchronized
    fun hasCommits(): Boolean =
        isRepo() && Git.open(dir).use { it.repository.resolve("HEAD") != null }

    /** The id of the commit HEAD points to, or null when there are no commits. */
    @Synchronized
    fun headId(): String? =
        if (!isRepo()) null else Git.open(dir).use { it.repository.resolve("HEAD")?.name }

    /** Reads a file from the working tree as UTF-8, or returns null when it does not exist.
     * Throws IOException when the path exists but is not a readable file. */
    fun readFile(path: String): String? {
        val file = File(dir, path)
        if (!file.exists()) return null
        if (!file.isFile) throw java.io.IOException("$path is not a file")
        return file.readText(StandardCharsets.UTF_8)
    }

    /**
     * Writes a file in the working tree as UTF-8. The text goes to a temporary file first and is then
     * renamed over the target, so a reader never sees a half-written file. Nothing is committed.
     */
    fun writeFile(path: String, text: String) {
        val target = File(dir, path)
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        // A link left there would be followed, and what it points to overwritten.
        Files.deleteIfExists(temp.toPath())
        FileOutputStream(temp).use {
            it.write(text.toByteArray(StandardCharsets.UTF_8))
            // On the disk before the rename, or a power cut can leave the file empty.
            it.fd.sync()
        }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    /**
     * The newest committed text of [path] that is not blank, or null when no commit has one.
     * Throws IOException when a commit on the way cannot be read.
     */
    @Synchronized
    fun lastContent(path: String): String? {
        if (!isRepo()) return null
        return Git.open(dir).use { git ->
            val repository = git.repository
            val head = repository.resolve("HEAD") ?: return@use lastStaged(repository, path)
            RevWalk(repository).use { walk ->
                // From parent to parent: the times are no help when the phone's clock was set back.
                generateSequence(walk.parseCommit(head)) { commit -> commit.parents.firstOrNull()?.let { walk.parseCommit(it) } }
                    .mapNotNull { TreeWalk.forPath(repository, path, it.tree)?.use { file -> file.getObjectId(0) } }
                    .distinct()
                    .map { String(repository.open(it).bytes, StandardCharsets.UTF_8) }
                    .firstOrNull { !GymLogFiles.isBlank(it) }
            }
        }
    }

    /** The text of [path] in git's index, which still names the last commit's files when the branch file is lost. */
    private fun lastStaged(repository: Repository, path: String): String? = try {
        repository.readDirCache().getEntry(path)
            ?.let { String(repository.open(it.objectId).bytes, StandardCharsets.UTF_8) }
            ?.takeIf { !GymLogFiles.isBlank(it) }
    } catch (_: Exception) {
        null
    }

    /**
     * Stages exactly [paths] and commits them as Gym Tracker at [time].
     *
     * @return the new commit id, or null when the staged tree equals HEAD (no commit is made).
     */
    @Synchronized
    fun commit(paths: List<String>, message: String, time: OffsetDateTime = OffsetDateTime.now()): String? {
        if (paths.isEmpty()) return null
        return Git.open(dir).use { git ->
            val add = git.add()
            paths.forEach { add.addFilepattern(it) }
            add.call()
            val status = git.status().call()
            if (status.added.isEmpty() && status.changed.isEmpty() && status.removed.isEmpty()) {
                return@use null
            }
            val identity = identity(time)
            git.commit().setMessage(message).setAuthor(identity).setCommitter(identity).call().name
        }
    }

    /** The first of [paths] that [commit] could not take, because a .gitignore file leaves it out, or null. */
    @Synchronized
    fun leftOut(paths: List<String>): String? {
        if (paths.isEmpty()) return null
        return Git.open(dir).use { git ->
            val index = git.repository.readDirCache()
            paths.firstOrNull { index.getEntry(it) == null }
        }
    }

    /**
     * Fetches the remote's `main` and says how it relates to the local history.
     * Remote-tracking refs are updated by the fetch.
     */
    fun compareWithRemote(remote: Remote): RemoteState = synchronized(networkLock) { compare(remote) }

    private fun compare(remote: Remote): RemoteState = Git.open(dir).use { git ->
        val fetch = git.fetch()
            .setRemote(remote.url)
            .setRefSpecs(RefSpec("+refs/heads/*:refs/remotes/origin/*"))
            .setTimeout(TIMEOUT_SECONDS)
        remote.transport?.let { fetch.setTransportConfigCallback(it) }
        val result = fetch.call()

        val remoteId = result.getAdvertisedRef(MAIN_REF)?.objectId
            ?: return@use RemoteState.EMPTY
        val localId = git.repository.resolve("HEAD")
            ?: return@use RemoteState.RESTORE_AVAILABLE
        if (localId == remoteId) return@use RemoteState.IN_SYNC

        RevWalk(git.repository).use { walk ->
            walk.revFilter = RevFilter.MERGE_BASE
            walk.markStart(walk.parseCommit(localId))
            walk.markStart(walk.parseCommit(remoteId))
            val base = walk.next()
            when {
                base == null -> RemoteState.UNRELATED
                base == remoteId -> RemoteState.LOCAL_AHEAD
                base == localId -> RemoteState.REMOTE_AHEAD
                else -> RemoteState.DIVERGED
            }
        }
    }

    /** Whether the remote has a `main` branch. Neither reads nor changes the repository on this phone. */
    fun hasHistory(remote: Remote): Boolean {
        val list = Git.lsRemoteRepository().setRemote(remote.url).setHeads(true).setTimeout(TIMEOUT_SECONDS)
        remote.transport?.let { list.setTransportConfigCallback(it) }
        return list.call().any { it.name == MAIN_REF }
    }

    /**
     * Pushes local `main` to the remote's `main`. Never forced: a remote that has moved on is
     * refused and left unchanged. Transport failures throw.
     */
    fun push(remote: Remote): PushResult = synchronized(networkLock) { pushLocked(remote) }

    private fun pushLocked(remote: Remote): PushResult = Git.open(dir).use { git ->
        val push = git.push()
            .setRemote(remote.url)
            .setRefSpecs(RefSpec("refs/heads/main:refs/heads/main"))
            .setTimeout(TIMEOUT_SECONDS)
        remote.transport?.let { push.setTransportConfigCallback(it) }
        val updates = push.call().flatMap { it.remoteUpdates }
        val refused = updates.firstOrNull {
            it.status != RemoteRefUpdate.Status.OK && it.status != RemoteRefUpdate.Status.UP_TO_DATE
        }
        when {
            refused != null -> PushResult.Rejected(
                reason = refused.message?.takeIf { it.isNotBlank() } ?: refused.status.name,
                remoteMovedOn = refused.status == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD ||
                    refused.status == RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED,
            )
            updates.any { it.status == RemoteRefUpdate.Status.OK } -> PushResult.Ok
            else -> PushResult.UpToDate
        }
    }

    /**
     * Replaces the local repository with a clone of the remote's `main`.
     *
     * The clone is made in a temporary sibling folder first. Only when it has succeeded is the
     * current folder swapped out, so a failed download leaves the local repository untouched.
     * A local folder that holds commits or any data file is never deleted: it is moved to a sibling named
     * `<dir name>-replaced-<number>` (epoch seconds, or higher) and that folder is returned. Null means there was
     * nothing worth keeping.
     */
    fun adoptRemote(remote: Remote): File? = synchronized(networkLock) { synchronized(this) { adopt(remote) } }

    private fun adopt(remote: Remote): File? {
        val parent = dir.absoluteFile.parentFile
        // Above every earlier number, also when the clock was set back: none is reused, and init takes the highest.
        val last = parent.list().orEmpty().mapNotNull { it.substringAfter("${dir.name}-replaced-", "").toLongOrNull() }.maxOrNull() ?: 0
        val stamp = maxOf(Instant.now().epochSecond, last + 1)
        val incoming = File(parent, "${dir.name}-incoming-$stamp")
        incoming.deleteRecursively()
        try {
            val clone = Git.cloneRepository()
                .setURI(remote.url)
                .setDirectory(incoming)
                .setBranch(BRANCH)
                .setTimeout(TIMEOUT_SECONDS)
            remote.transport?.let { clone.setTransportConfigCallback(it) }
            clone.call().close()
            checkHasData(incoming)
        } catch (e: Exception) {
            incoming.deleteRecursively()
            throw e
        }

        var replaced: File? = null
        if (dir.exists()) {
            val worthKeeping = mayHaveCommits() || dir.listFiles().orEmpty().any { it.name != ".git" }
            if (worthKeeping) {
                val aside = File(parent, "${dir.name}-replaced-$stamp")
                if (!dir.renameTo(aside)) {
                    incoming.deleteRecursively()
                    error("Could not move ${dir.path} aside")
                }
                replaced = aside
            } else {
                dir.deleteRecursively()
            }
        }
        if (!incoming.renameTo(dir)) {
            // Put the old repository back so nothing is lost, then report the failure.
            replaced?.let { dir.deleteRecursively(); it.renameTo(dir) }
            incoming.deleteRecursively()
            error("Could not move the restored repository into place")
        }
        syncCommits()
        return replaced
    }

    /**
     * Throws [RestoreRefusedException] when the cloned repository in [folder] would leave this phone
     * without its list. A phone without any commit or file has none to lose and may take a repository without data.
     */
    private fun checkHasData(folder: File) {
        val backup = GitStore(folder)
        try {
            val texts = GymLogFiles.ALL.associateWith { path -> backup.readFile(path)?.takeIf { !GymLogFiles.isBlank(it) } }
            GymLogFiles.read(texts)
        } catch (e: GymLogFormatException) {
            throw RestoreRefusedException("The backup cannot be read (${e.message}). Nothing was replaced.")
        }
        val hasList = mayHaveCommits() || GymLogFiles.NEEDED.any { File(dir, it).exists() }
        if (hasList && GymLogFiles.NEEDED.all { backup.lastContent(it) == null }) {
            val note = if (File(folder, "workout.md").exists()) " The note from Gym Tracker 1.0 is still in the repository, in the file workout.md." else ""
            throw RestoreRefusedException(
                "This repository has no exercise list that this version can read, so nothing was replaced.$note To back up this phone, connect an empty repository.",
            )
        }
    }

    /** True as well when the repository is too damaged to tell, so a restore can still replace it. */
    private fun mayHaveCommits(): Boolean = try {
        hasCommits()
    } catch (_: Exception) {
        true
    }

    /** Whether the repository folder is there. Without it [headId] is null as well. */
    fun isRepo(): Boolean = File(dir, ".git").isDirectory

    companion object {
        private fun identity(time: OffsetDateTime) =
            PersonIdent(AUTHOR_NAME, AUTHOR_EMAIL, time.toInstant(), time.offset)

    }
}
