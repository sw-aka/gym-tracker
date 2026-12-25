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
import kotlinx.coroutines.withContext
import org.apache.sshd.common.SshException
import java.io.File
import java.util.concurrent.TimeUnit

/** What the sync indicator shows. */
sealed interface SyncStatus {
    data object NotSetUp : SyncStatus
    data class Synced(val atMillis: Long) : SyncStatus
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

    /** The list on this phone cannot be read and the remote has a history that could replace it. */
    data object RestoreLocked : ConnectResult
    data class Failed(val message: String) : ConnectResult
}

/**
 * Backup to the git remote.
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
) {
    private val _status = MutableStateFlow(currentStatus())
    val status: StateFlow<SyncStatus> = _status

    /** Called after every local commit. */
    fun onLocalCommit() {
        if (!settings.connected) return
        settings.pending = true
        if (settings.lastError?.startsWith(UNREACHABLE) == true) settings.lastError = null
        publish()
        schedulePush()
    }

    /**
     * Fetches from [urlInput] and compares histories. Saves nothing. While the list is locked it only
     * asks the remote whether it has a history: git may not be able to fetch into a damaged one.
     */
    suspend fun connect(urlInput: String): ConnectResult = withContext(Dispatchers.IO) {
        val parsed = RemoteUrls.parse(urlInput) ?: return@withContext ConnectResult.InvalidUrl
        var presented: String? = null
        try {
            gym.flush()
            if (gym.isLocked()) {
                val hasHistory = withRemote(parsed, { presented = it }) { store.hasHistory(it) }
                return@withContext if (hasHistory) ConnectResult.RestoreLocked else ConnectResult.Failed(NO_BACKUP)
            }
            ConnectResult.Compared(withRemote(parsed, { presented = it }) { store.compareWithRemote(it) })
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
    }

    /** Makes [urlInput] the backup remote and pushes. Returns an error message or null. */
    suspend fun useRemote(urlInput: String): String? = withContext(NonCancellable + Dispatchers.IO) {
        val parsed = RemoteUrls.parse(urlInput) ?: return@withContext "That is not an SSH git URL."
        settings.remoteUrl = parsed.url
        settings.connected = true
        settings.lastError = null
        settings.pending = true
        publish()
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
     * repository, if it held anything, is kept aside in app storage.
     * Returns an error message or null.
     */
    suspend fun restore(urlInput: String): String? = withContext(NonCancellable + Dispatchers.IO) {
        val parsed = RemoteUrls.parse(urlInput) ?: return@withContext "That is not an SSH git URL."
        try {
            // One uninterruptible step: nothing may write to the repository while it is swapped,
            // and leaving the Settings screen must not stop it half way.
            gym.replaceRepository { withRemote(parsed) { store.adoptRemote(it) } }
        } catch (e: Exception) {
            return@withContext explain(e)
        }
        settings.remoteUrl = parsed.url
        settings.connected = true
        settings.pending = false
        settings.lastError = null
        settings.lastSyncAt = System.currentTimeMillis()
        publish()
        null
    }

    /** Stops backing up. The remote and the local repository are left as they are. */
    fun disconnect() {
        settings.connected = false
        settings.lastError = null
        publish()
    }

    enum class PushOutcome { DONE, RETRY, FAILED }

    /** One push attempt. Used by the background worker and by "Sync now". */
    suspend fun pushNow(attempt: Int = 0): PushOutcome = withContext(Dispatchers.IO) {
        if (!settings.connected) return@withContext PushOutcome.DONE
        val parsed = settings.remoteUrl?.let { RemoteUrls.parse(it) } ?: return@withContext PushOutcome.DONE
        var presented: String? = null
        val headBefore = store.headId()
        if (headBefore == null && store.isRepo()) {
            // Nothing has been logged yet, so there is nothing to push. The first change will be.
            settings.pending = store.headId() != null
            settings.lastError = null
            publish()
            return@withContext PushOutcome.DONE
        }
        val outcome = try {
            when (val result = withRemote(parsed, { presented = it }) { store.push(it) }) {
                PushResult.Ok, PushResult.UpToDate -> {
                    // A commit made while this push was running has not been sent yet.
                    settings.pending = store.headId() != headBefore
                    settings.lastError = null
                    settings.lastSyncAt = System.currentTimeMillis()
                    PushOutcome.DONE
                }
                is PushResult.Rejected -> {
                    val why = if (result.remoteMovedOn) {
                        "The remote has changes this phone does not have."
                    } else {
                        "The server refused the backup: ${result.reason.trim().trimEnd('.')}."
                    }
                    settings.lastError = "$why Backup is paused; nothing on the phone is lost."
                    PushOutcome.FAILED
                }
            }
        } catch (e: Exception) {
            val pinned = settings.pinnedFingerprint(parsed.host, parsed.port)
            when {
                presented != null && presented != pinned -> {
                    settings.lastError = "The server's host key changed. Backup is paused. " +
                        "Open Settings and connect again to review the new key."
                    PushOutcome.FAILED
                }
                // Only a plain network problem is retried quietly. Everything else (refused key,
                // missing repository, read-only key, unreadable phone key, anything unknown) is
                // shown, so backup can never be stuck without the user knowing.
                isNetworkProblem(e) && attempt < MAX_QUIET_RETRIES -> PushOutcome.RETRY
                isNetworkProblem(e) -> {
                    settings.lastError = "$UNREACHABLE Backup will try again after the next change."
                    PushOutcome.FAILED
                }
                else -> {
                    settings.lastError = explain(e) + " Backup is paused."
                    PushOutcome.FAILED
                }
            }
        }
        publish()
        outcome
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

    private fun schedulePush() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("push", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    private fun publish() {
        _status.value = currentStatus()
    }

    private fun currentStatus(): SyncStatus {
        val error = settings.lastError
        return when {
            !settings.connected -> SyncStatus.NotSetUp
            error != null -> SyncStatus.Failed(error)
            settings.pending -> SyncStatus.Pending
            else -> SyncStatus.Synced(settings.lastSyncAt)
        }
    }

    private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(12).toList()

    /** True only for failures that mean "the network is not there right now". */
    private fun isNetworkProblem(e: Exception): Boolean = causes(e).any {
        it is java.net.UnknownHostException || it is java.net.ConnectException ||
            it is java.net.NoRouteToHostException || it is java.io.InterruptedIOException ||
            it is java.nio.channels.UnresolvedAddressException ||
            it is java.util.concurrent.TimeoutException ||
            // MINA sshd reports a silent server with either this or a TimeoutException, and a server that
            // hangs up before login with this. A refused key or host key has its own message.
            (it is SshException && it.message == "Session is being closed") ||
            (it is java.net.SocketException && it.message.orEmpty().contains("unreachable", ignoreCase = true))
    }

    /** Turns a transport exception into a sentence. Never includes key material. */
    private fun explain(e: Exception): String {
        causes(e).firstOrNull { it is KeyLostException || it is RestoreRefusedException }?.let { return it.message.orEmpty() }
        val text = causes(e).mapNotNull { it.message }.joinToString(" ")
        return when {
            "Cannot log in" in text || "Auth fail" in text || "authentication" in text.lowercase() -> REFUSED
            "UnknownHost" in text || "resolve" in text.lowercase() -> "The host could not be found. Check the URL and the network."
            "timed out" in text.lowercase() || "timeout" in text.lowercase() || "refused" in text.lowercase() ||
                "unreachable" in text.lowercase() -> "The server could not be reached. Check the URL and the network."
            "not found" in text.lowercase() || "does not appear to be a git repository" in text ->
                "The server answered, but the repository was not found. Check the path in the URL."
            else -> "Could not connect: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    private companion object {
        /** Background attempts (with growing waits) before an unreachable server is reported. */
        const val MAX_QUIET_RETRIES = 6
        const val UNREACHABLE = "The server could not be reached after several tries."
        const val NO_BACKUP = "The list on this phone cannot be read, and this repository has no backup to restore. " +
            "Nothing was changed. Connect the repository that has your backup."
        const val REFUSED = "The server refused this phone's key. Add the public key shown in Settings " +
            "to the remote as a deploy key with write access."
    }
}

/** Pushes in the background when the network is available. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        when ((applicationContext as GymApp).sync.pushNow(runAttemptCount)) {
            SyncManager.PushOutcome.DONE -> Result.success()
            SyncManager.PushOutcome.RETRY -> Result.retry()
            SyncManager.PushOutcome.FAILED -> Result.failure()
        }
}
