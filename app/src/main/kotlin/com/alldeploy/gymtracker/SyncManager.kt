package com.alldeploy.gymtracker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.alldeploy.gymtracker.git.GitStore
import com.alldeploy.gymtracker.git.HostKeyVerifier
import com.alldeploy.gymtracker.git.ParsedRemote
import com.alldeploy.gymtracker.git.PushResult
import com.alldeploy.gymtracker.git.Remote
import com.alldeploy.gymtracker.git.RemoteState
import com.alldeploy.gymtracker.git.RemoteUrls
import com.alldeploy.gymtracker.git.RestoreRefusedException
import com.alldeploy.gymtracker.git.SshTransportConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.sshd.common.SshException
import org.eclipse.jgit.errors.RepositoryNotFoundException
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** What the sync indicator shows. */
sealed interface SyncStatus {
    data object NotSetUp : SyncStatus
    data class Synced(val atMillis: Long) : SyncStatus

    /** Connected, but nothing has been sent because nothing has been logged. */
    data object NothingYet : SyncStatus
    data object Pending : SyncStatus
    data class Failed(val message: String) : SyncStatus
}

/** The outcome of trying to reach a remote for the first time. */
sealed interface ConnectResult {
    data object InvalidUrl : ConnectResult

    /** The host was never seen before: the user must confirm this fingerprint. */
    data class ConfirmHostKey(val fingerprint: String) : ConnectResult

    /** The host presented a different key from the pinned one. Nothing was sent. */
    data class HostKeyChanged(val pinned: String, val presented: String) : ConnectResult

    /** The remote was reached and compared with the local history. */
    data class Compared(val state: RemoteState) : ConnectResult

    /**
     * The remote is empty, and an earlier save on the phone is damaged, so it cannot take the
     * phone's history. It could take a new one, see [SyncManager.startNewHistory].
     */
    data object NeedsNewHistory : ConnectResult
    data class Failed(val message: String) : ConnectResult
}

/**
 * Backup to the git remote. [version] is the version code of the app.
 *
 * Trust on first use: a host key is accepted only if its fingerprint was
 * confirmed by the user and pinned in [Settings]. Pushes are never forced.
 */
class SyncManager(
    private val context: Context,
    private val store: GitStore,
    private val vault: KeyVault,
    private val settings: Settings,
    private val home: File,
    private val gym: GymRepository,
    private val version: Int,
) {
    private val _status = MutableStateFlow(currentStatus())
    val status: StateFlow<SyncStatus> = _status

    private val _restoring = MutableStateFlow(false)

    /** True while a restore runs. It goes on when the screen that started it is closed. */
    val restoring: StateFlow<Boolean> = _restoring

    private val _restoreProblem = MutableStateFlow<String?>(null)

    /** Why the last restore failed, until the user has seen it. */
    val restoreProblem: StateFlow<String?> = _restoreProblem

    /**
     * Held by a push, by a restore and while the address changes, so a history only goes to the
     * address that belongs to it. Taken before the git thread is asked for anything, never on it.
     */
    private val remoteInUse = Mutex()

    /** Called after every local commit. */
    fun onLocalCommit() {
        if (!settings.connected) return
        settings.pending = true
        if (settings.lastError?.startsWith(UNREACHABLE) == true) settings.lastError = null
        publish()
        schedulePush()
    }

    /**
     * Run once per process, after the repository was opened. The app can end after a commit was
     * made and before it was noted as waiting, so the last commit is compared with the last one
     * that was sent.
     */
    suspend fun checkSent(): Unit = withContext(Dispatchers.IO) {
        try {
            val updated = settings.startedVersion != version
            settings.startedVersion = version
            if (settings.restoreNote != null) {
                val restored = remoteInUse.withLock {
                    gym.flush()
                    finishRestore()
                }
                if (restored) {
                    schedulePush()
                    return@withContext
                }
            }
            if (updated && mayBeOutdated()) {
                schedulePush(ExistingWorkPolicy.KEEP)
                return@withContext
            }
            if (!settings.connected || settings.pending) return@withContext
            gym.flush()
            val head = store.headId() ?: return@withContext
            val sent = settings.lastPushedId
            if (head == sent || settings.pending) return@withContext
            if (sent == null && settings.lastSyncAt != 0L) {
                // An earlier release did not write down what it sent. One push finds out, and until
                // then nothing is known that would make the status wrong.
                if (settings.lastError == null) schedulePush(ExistingWorkPolicy.KEEP)
                return@withContext
            }
            settings.pending = true
            publish()
            if (waitingForNetwork()) schedulePush()
        } catch (_: Exception) {
            // A repository that cannot be read is reported by the list and by the next push.
        }
    }

    /**
     * After a restore that ended early: the app was killed or an error came. When the repository
     * was replaced, its address becomes the backup remote, and true is returned. What the remote
     * has is left open, so the next push finds out. Only call with [remoteInUse] held.
     */
    private fun finishRestore(): Boolean {
        val note = settings.restoreNote ?: return false
        // Without a repository nothing was replaced. The note stays until there is one again.
        val replaced = store.wasReplaced(note.mark, note.headBefore) ?: return false
        if (replaced) {
            settings.lastPushedId = null
            settings.lastSyncAt = 0
            settings.pending = true
            settings.lastError = null
            settings.remoteUrl = note.url
            settings.connected = true
        }
        settings.restoreNote = null
        publish()
        return replaced
    }

    /**
     * Notes that the remote has the commit [sent]. The flag goes down before the last commit is
     * read, so a commit made at the same moment always ends up as waiting.
     */
    internal fun markSent(sent: String?) {
        settings.lastPushedId = sent
        settings.pending = false
        if (runCatching { store.headId() }.getOrNull() != sent) settings.pending = true
    }

    /** Called when the app comes to the front: tries again if changes are still waiting for the network. */
    fun onAppOpened() {
        if (waitingForNetwork()) schedulePush(ExistingWorkPolicy.KEEP)
    }

    /** Changes that only need the server to be reachable, not an answer from the user. */
    private fun waitingForNetwork(): Boolean =
        unreachable() || (settings.connected && settings.lastError == null && settings.pending)

    /** The quiet retries ran out and no push has got through since. */
    private fun unreachable(): Boolean =
        settings.connected && settings.lastError?.startsWith(UNREACHABLE) == true

    /**
     * An error another release of the app has stored can be one that this release does not have any
     * more. A changed host key and a refused phone key wait for the user, whatever the release.
     */
    private fun mayBeOutdated(): Boolean =
        settings.connected && settings.lastError?.startsWith(KEY_REFUSED) == false && !hostKeyWarned()

    /** The server showed another host key. Stays until a push gets through or the user connects again. */
    private fun hostKeyWarned(): Boolean = settings.lastError?.startsWith(HOST_KEY_CHANGED) == true

    /** Fetches from [urlInput] and compares histories. Saves nothing. */
    suspend fun connect(urlInput: String): ConnectResult = withContext(Dispatchers.IO) {
        val parsed = RemoteUrls.parse(urlInput) ?: return@withContext ConnectResult.InvalidUrl
        _restoreProblem.value = null
        var presented: String? = null
        try {
            gym.flush()
            if (!store.isRepo()) return@withContext ConnectResult.Failed("$NOT_OPENED Restart the app, then connect.")
            val state = withRemote(parsed, { presented = it }) { store.compareWithRemote(it) }
            // Before the address changes: the present one may still take every change, or have the backup.
            if (state == RemoteState.EMPTY) {
                if (store.cannotBeOpened() || (store.headId() == null && store.hadCommits())) {
                    return@withContext ConnectResult.Failed(HISTORY_DAMAGED)
                }
                if (!store.canStartNewRemote()) return@withContext ConnectResult.NeedsNewHistory
            }
            ConnectResult.Compared(state)
        } catch (e: Exception) {
            val pinned = settings.pinnedFingerprint(parsed.host, parsed.port)
            val seen = presented
            when {
                seen != null && pinned == null -> ConnectResult.ConfirmHostKey(seen)
                seen != null && pinned != seen -> ConnectResult.HostKeyChanged(pinned.orEmpty(), seen)
                else -> ConnectResult.Failed(explain(e))
            }
        }
    }

    /** Pins [fingerprint] for the host in [urlInput]. Only call after the user confirmed it. */
    fun trust(urlInput: String, fingerprint: String) {
        val parsed = RemoteUrls.parse(urlInput) ?: return
        settings.pin(parsed.host, parsed.port, fingerprint)
        // The user has answered the warning, whatever comes of the connection.
        val backup = settings.remoteUrl?.let { RemoteUrls.parse(it) }
        if (hostKeyWarned() && backup?.host == parsed.host && backup?.port == parsed.port) {
            settings.lastError = null
            publish()
        }
    }

    /** Makes [urlInput] the backup remote and pushes. Returns an error message or null. */
    suspend fun useRemote(urlInput: String): String? = withContext(NonCancellable + Dispatchers.IO) {
        val parsed = RemoteUrls.parse(urlInput) ?: return@withContext "That is not an SSH git URL."
        remoteInUse.withLock {
            // The last backup time belongs to the remote it was sent to.
            if (settings.remoteUrl != parsed.url) settings.lastSyncAt = 0
            settings.lastPushedId = null
            settings.remoteUrl = parsed.url
            settings.connected = true
            settings.lastError = null
            settings.pending = true
            settings.restoreNote = null
            publish()
        }
        when (pushNow()) {
            PushOutcome.DONE -> null
            PushOutcome.RETRY -> retryLater()
            PushOutcome.FAILED -> settings.lastError
        }
    }

    /**
     * Pushes because the user asked for it. Returns a message when the push has to wait for the
     * network, null otherwise: [status] shows every other outcome.
     */
    suspend fun syncNow(): String? = withContext(NonCancellable + Dispatchers.IO) {
        if (pushNow() == PushOutcome.RETRY) retryLater() else null
    }

    private fun retryLater(): String {
        schedulePush()
        return "Could not push yet. It will be retried when the network is available."
    }

    /**
     * Replaces the local repository with the remote's history. The old local
     * repository, if it held anything, is kept aside in app storage. With [mustContainLocal]
     * nothing happens unless the backup has everything on this phone.
     * Returns an error message or null.
     */
    suspend fun restore(urlInput: String, mustContainLocal: Boolean = false): String? = withContext(NonCancellable + Dispatchers.IO) {
        _restoring.value = true
        _restoreProblem.value = null
        try {
            remoteInUse.withLock {
                replaceLocal(urlInput, isSent = true) { to, mark ->
                    withRemote(to) { store.adoptRemote(it, mustContainLocal, mark) }
                }
            }.also { _restoreProblem.value = it }
        } finally {
            _restoring.value = false
        }
    }

    /**
     * Starts a new history with the list as it is now, and backs it up to [urlInput], which must be
     * empty. For [ConnectResult.NeedsNewHistory]. The old repository is kept aside in app storage.
     * Returns an error message or null.
     */
    suspend fun startNewHistory(urlInput: String): String? = withContext(NonCancellable + Dispatchers.IO) {
        remoteInUse.withLock { replaceLocal(urlInput, isSent = false) { _, mark -> store.startNewHistory(mark) } }
            ?: when (pushNow()) {
                PushOutcome.DONE -> null
                PushOutcome.RETRY -> retryLater()
                PushOutcome.FAILED -> settings.lastError
            }
    }

    /** Runs [swap], which gets the id for the new repository. [isSent] when the remote has all of it. */
    private suspend fun replaceLocal(urlInput: String, isSent: Boolean, swap: (ParsedRemote, String) -> Unit): String? {
        val parsed = RemoteUrls.parse(urlInput) ?: return "That is not an SSH git URL."
        var replaced = false
        try {
            // One uninterruptible step: nothing may write to the repository while it is swapped,
            // and leaving the Settings screen must not stop it half way.
            gym.replaceRepository {
                // The old folder waits next to its place until a start can move it back. Until then
                // nothing could tell a finished restore from one that never happened.
                if (!store.isRepo()) throw RestoreRefusedException("$NOT_OPENED Restart the app, then restore.")
                // One that was cut off may have replaced the repository already.
                runCatching { finishRestore() }
                val mark = UUID.randomUUID().toString()
                settings.restoreNote = RestoreNote(parsed.url, runCatching { store.headId() }.getOrNull(), mark)
                try {
                    swap(parsed, mark)
                } catch (e: Exception) {
                    // The error can also come after the swap. When that cannot be found out now, the
                    // note stays and the next push or start does it.
                    replaced = runCatching { finishRestore() }.getOrDefault(false)
                    throw e
                }
                // Still on the git thread: a change that waits for the restore is committed after
                // this, so it is seen as not sent yet.
                settings.remoteUrl = parsed.url
                settings.connected = true
                settings.lastError = null
                settings.lastSyncAt = if (isSent) System.currentTimeMillis() else 0
                markSent(if (isSent) runCatching { store.headId() }.getOrNull() else null)
                settings.restoreNote = null
            }
        } catch (e: Exception) {
            if (replaced) runCatching { schedulePush() }
            return explain(e)
        }
        publish()
        // The new repository is in place, whether a push can be queued or not.
        if (settings.pending) runCatching { schedulePush() }
        return null
    }

    /** Called when [shown] was on screen in Settings, so it need not be shown again. */
    fun restoreProblemSeen(shown: String) {
        _restoreProblem.compareAndSet(shown, null)
    }

    /** Stops backing up. The remote and the local repository are left as they are. */
    suspend fun disconnect() {
        // At once, for the screen and for a push that has not started.
        settings.connected = false
        publish()
        withContext(NonCancellable + Dispatchers.IO) {
            // Again after a push or a restore that is running, which stores its own outcome.
            remoteInUse.withLock {
                settings.connected = false
                settings.lastError = null
                settings.restoreNote = null
                publish()
            }
        }
    }

    enum class PushOutcome { DONE, RETRY, FAILED }

    /** One push attempt. Used by the background worker and by "Sync now". */
    suspend fun pushNow(attempt: Int = 0): PushOutcome = withContext(Dispatchers.IO) {
        remoteInUse.withLock { pushLocked(attempt) }
    }

    private suspend fun pushLocked(attempt: Int): PushOutcome {
        if (!settings.connected && settings.restoreNote == null) return PushOutcome.DONE
        // A background push can start the app: this waits until the repository is open, and commits
        // what an earlier run left behind. The git thread never waits for a push that is here.
        gym.flush()
        var presented: String? = null
        var emptied = false
        val headBefore = try {
            finishRestore()
            store.headId().also { emptied = it == null && store.hadCommits() }
        } catch (e: Exception) {
            settings.lastError = if (store.cannotBeOpened()) {
                HISTORY_DAMAGED
            } else {
                "The history on this phone could not be read (${reason(e)}). $TRIES_AGAIN"
            }
            publish()
            return PushOutcome.FAILED
        }
        if (!settings.connected) return PushOutcome.DONE
        val parsed = settings.remoteUrl?.let { RemoteUrls.parse(it) } ?: return PushOutcome.DONE
        if (emptied) {
            settings.lastError = HISTORY_DAMAGED
            publish()
            return PushOutcome.FAILED
        }
        if (!store.isRepo()) {
            settings.lastError = "$NOT_OPENED Restart the app, then press Sync now."
            publish()
            return PushOutcome.FAILED
        }
        if (headBefore == null) {
            // Nothing has been logged yet, so there is nothing to push. The first change will be.
            markSent(null)
            settings.lastSyncAt = 0
            settings.lastError = null
            publish()
            return PushOutcome.DONE
        }
        // An earlier release did not write down what it sent, or this change was never noted.
        if (settings.lastPushedId != headBefore) settings.pending = true
        val outcome = try {
            val result = withRemote(parsed, { presented = it }) { store.push(it) }
            when (result) {
                PushResult.Ok, PushResult.UpToDate -> {
                    // A commit made while this push was running has not been sent yet.
                    markSent(headBefore)
                    settings.lastError = null
                    settings.lastSyncAt = System.currentTimeMillis()
                    PushOutcome.DONE
                }
                is PushResult.Rejected -> {
                    settings.lastError = rejectionMessage(result)
                    PushOutcome.FAILED
                }
            }
        } catch (e: Exception) {
            val pinned = settings.pinnedFingerprint(parsed.host, parsed.port)
            when {
                presented != null && presented != pinned -> {
                    settings.lastError = "$HOST_KEY_CHANGED " +
                        "Nothing is sent while the key is different. Press Connect in Settings to check the new key."
                    PushOutcome.FAILED
                }
                // Only a plain network problem is retried quietly. Everything else (refused key,
                // missing repository, read-only key, unreadable phone key, anything unknown) is
                // shown, so backup can never be stuck without the user knowing.
                isNetworkProblem(e) && attempt < MAX_QUIET_RETRIES -> {
                    // Another error is no longer the reason. If it still applies, it comes back
                    // once the server can be reached. "Could not be reached" stays until a push
                    // gets through: a new round of quiet retries says nothing against it. So does
                    // a changed host key: whoever changed it can cut connections too.
                    if (settings.lastError?.startsWith(UNREACHABLE) == false && !hostKeyWarned()) {
                        settings.lastError = null
                        settings.pending = true
                    }
                    PushOutcome.RETRY
                }
                // Nothing is known that would answer the warning, so nothing replaces it.
                hostKeyWarned() && (isNetworkProblem(e) || presented == null) -> PushOutcome.FAILED
                isNetworkProblem(e) -> {
                    settings.lastError = "$UNREACHABLE Backup will try again in a few hours, or after the next change."
                    pushLater()
                    PushOutcome.FAILED
                }
                else -> {
                    settings.lastError = explain(e) + " $TRIES_AGAIN"
                    PushOutcome.FAILED
                }
            }
        }
        publish()
        return outcome
    }

    /**
     * A push from the background worker. A [later] run is the slow follow-up of [pushLater]: a
     * single try, repeated only while the server is still unreachable.
     */
    internal suspend fun backgroundPush(later: Boolean, attempt: Int): PushOutcome {
        if (!later) return if (nothingWaits()) PushOutcome.DONE else pushNow(attempt)
        if (!unreachable()) return PushOutcome.DONE
        val outcome = pushNow(MAX_QUIET_RETRIES)
        return if (outcome == PushOutcome.FAILED && unreachable()) PushOutcome.RETRY else outcome
    }

    /**
     * True when the remote is known to have the last commit. Every change made offline queues a
     * push of its own; the first one sends them all, and the others end here without a login.
     */
    private suspend fun nothingWaits(): Boolean = withContext(Dispatchers.IO) {
        gym.flush()
        val sent = settings.lastPushedId
        settings.restoreNote == null && sent != null && !settings.pending && settings.lastError == null &&
            runCatching { store.headId() }.getOrNull() == sent
    }

    private fun <T> withRemote(
        parsed: ParsedRemote,
        onHostKey: (String) -> Unit = {},
        block: (Remote) -> T,
    ): T {
        val pinned = settings.pinnedFingerprint(parsed.host, parsed.port)
        val verifier = HostKeyVerifier { fingerprint ->
            onHostKey(fingerprint)
            pinned != null && pinned == fingerprint
        }
        // The decrypted key lives only inside this call.
        return SshTransportConfig(home, vault.load(), verifier).use { block(Remote(parsed.url, it)) }
    }

    private fun schedulePush(policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(whenConnected)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("push", policy, request)
    }

    /**
     * After the quick retries: one try every five hours (the longest wait WorkManager allows
     * between retries), and only with a network, so a server that is gone costs next to nothing.
     */
    private fun pushLater() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(SyncWorker.LATER to true))
            .setConstraints(whenConnected)
            .setInitialDelay(LATER_HOURS, TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, LATER_HOURS, TimeUnit.HOURS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("push-later", ExistingWorkPolicy.KEEP, request)
    }

    private val whenConnected: Constraints
        get() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** One at a time, so an older status never replaces a newer one. */
    @Synchronized
    private fun publish() {
        _status.value = currentStatus()
    }

    private fun currentStatus(): SyncStatus {
        val error = settings.lastError
        return when {
            !settings.connected -> SyncStatus.NotSetUp
            error != null -> SyncStatus.Failed(error)
            settings.pending -> SyncStatus.Pending
            settings.lastSyncAt == 0L -> SyncStatus.NothingYet
            else -> SyncStatus.Synced(settings.lastSyncAt)
        }
    }

    /** Turns a transport exception into a sentence. Never includes key material. */
    private fun explain(e: Exception): String {
        causes(e).firstOrNull { it is KeyLostException || it is RestoreRefusedException }?.let { return it.message.orEmpty() }
        // Its own words are "repository not found", as those of a server are.
        if (causes(e).any { it is RepositoryNotFoundException }) return "$NOT_OPENED Restart the app and try again."
        val text = causes(e).mapNotNull { it.message }.joinToString(" ") { withoutAddresses(it) }
        return when {
            "Cannot log in" in text || "Auth fail" in text || "authentication" in text.lowercase() -> REFUSED
            "UnknownHost" in text || "resolve" in text.lowercase() -> "The host could not be found. Check the URL and the network."
            "timed out" in text.lowercase() || "timeout" in text.lowercase() || "refused" in text.lowercase() ||
                "unreachable" in text.lowercase() -> "The server could not be reached. Check the URL and the network."
            "not found" in text.lowercase() || "does not appear to be a git repository" in text ->
                "The server answered, but the repository was not found. Check the URL, and that this phone's key was added to it."
            else -> "That did not work: " + reason(e)
        }
    }

    /** What [e] says, without the address: messages are shown, stored and end up in screenshots. */
    private fun reason(e: Exception): String =
        shortened(withoutAddresses(e.message.orEmpty())).ifEmpty { e.javaClass.simpleName }

    private companion object {
        /** Background attempts (with growing waits) before an unreachable server is reported. */
        const val MAX_QUIET_RETRIES = 6
        const val LATER_HOURS = 5L
        const val HOST_KEY_CHANGED = "The server's host key changed."
        const val UNREACHABLE = "The server could not be reached after several tries."
        const val NOT_OPENED = "The data on this phone could not be opened."
        const val HISTORY_DAMAGED = "The history on this phone is damaged, so there is nothing to back up. " +
            "To restore a backup, connect in Settings to the repository that has it."
        const val TRIES_AGAIN = "Backup will try again after the next change, or when you press Sync now."
        /** How [REFUSED] begins. What follows was worded differently in earlier releases. */
        const val KEY_REFUSED = "The server refused this phone's key."
        const val REFUSED = "$KEY_REFUSED Add the public key shown in Settings " +
            "to the repository as a deploy key with write access."
    }
}

private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(12).toList()

/** [text] without the addresses in it: a repository called "timeout" says nothing about what went wrong. */
internal fun withoutAddresses(text: String): String = text.replace(ADDRESS, "")

/**
 * [text], which can come from a server, as one line of at most 200 characters, without characters that
 * are not seen: some of those can turn the direction of the words after them.
 */
internal fun shortened(text: String): String {
    val line = text.replace(UNSEEN, " ").replace(Regex("\\s+"), " ").trim()
    return if (line.length <= 200) line else line.take(200).trimEnd().trimEnd { it.isHighSurrogate() } + "..."
}

private val UNSEEN = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]")

private val ADDRESS = Regex("""\w+://\S+|\S+@\S+""")

/** True only for failures that mean "the network is not there right now". */
internal fun isNetworkProblem(e: Exception): Boolean = causes(e).any {
    it is java.net.UnknownHostException || it is java.net.ConnectException ||
        it is java.net.NoRouteToHostException || it is java.io.InterruptedIOException ||
        it is java.nio.channels.UnresolvedAddressException ||
        it is java.util.concurrent.TimeoutException ||
        // MINA sshd reports a silent server with either this or a TimeoutException, and a server that
        // hangs up before login with this. A refused key or host key has its own message.
        (it is SshException && it.message == "Session is being closed") ||
        // A connection that was cut. Java's asynchronous sockets report it as a plain IOException;
        // subclasses of that can carry the server's own words, so they do not count.
        ((it is java.net.SocketException || it.javaClass == java.io.IOException::class.java) &&
            CUT_CONNECTION.any { words -> it.message.orEmpty().contains(words, ignoreCase = true) }) ||
        (it is java.net.SocketException && it.message.orEmpty().contains("unreachable", ignoreCase = true))
}

private val CUT_CONNECTION = listOf("connection reset", "broken pipe", "software caused connection abort")

/** The sentence shown when the remote refuses a push. */
internal fun rejectionMessage(result: PushResult.Rejected): String {
    if (result.hasGap) {
        return "An earlier save on this phone is damaged, so its history cannot be sent. The list on " +
            "the phone still works. To go on, connect in Settings to the repository that has your backup and restore it. " +
            "That replaces the list with the one in the backup, which can be older. To keep the list, connect to a new empty " +
            "repository: the app then starts a new history."
    }
    if (result.damagedHere) {
        return "The backup has a save that was damaged on this phone, so new changes cannot be added to it. To replace " +
            "this phone's data with the backup, connect again in Settings. To keep this phone's data, connect to a new empty repository."
    }
    val why = if (result.remoteMovedOn) {
        "The repository has changes this phone does not have. Press Connect in Settings to see your choices."
    } else {
        "The server refused the backup: ${shortened(withoutAddresses(result.reason)).trimEnd('.')}."
    }
    return "$why Nothing on the phone is lost."
}

/** Pushes in the background when the network is available. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sync = (applicationContext as GymApp).sync
        return when (sync.backgroundPush(later = inputData.getBoolean(LATER, false), attempt = runAttemptCount)) {
            SyncManager.PushOutcome.DONE -> Result.success()
            SyncManager.PushOutcome.RETRY -> Result.retry()
            SyncManager.PushOutcome.FAILED -> Result.failure()
        }
    }

    companion object {
        /** Input: true for the slow follow-up tries, see SyncManager.pushLater. */
        const val LATER = "later"
    }
}
