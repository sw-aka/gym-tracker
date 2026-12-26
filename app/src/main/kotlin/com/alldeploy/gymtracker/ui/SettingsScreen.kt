package com.alldeploy.gymtracker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alldeploy.gymtracker.ConnectResult
import com.alldeploy.gymtracker.KeyVault
import com.alldeploy.gymtracker.Settings
import com.alldeploy.gymtracker.SyncManager
import com.alldeploy.gymtracker.SyncStatus
import com.alldeploy.gymtracker.git.RemoteState
import com.alldeploy.gymtracker.git.RemoteUrls
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The server in [address], for a question about it. */
private fun hostOf(address: String): String = RemoteUrls.parse(address)?.host ?: "this server"

/** A question the user must answer first. */
private sealed interface Prompt {
    // Each prompt remembers the URL it was raised for, so the answer always applies to that host.
    data class ConfirmKey(val target: String, val fingerprint: String) : Prompt
    data class KeyChanged(val target: String, val pinned: String, val presented: String) : Prompt
    data class Restore(val target: String, val state: RemoteState) : Prompt
    data class NewHistory(val target: String) : Prompt
    data object NewKey : Prompt
    data object StopBackup : Prompt
}

/**
 * Backup settings: the remote URL, the phone's public key to add to the remote,
 * connecting (with host key checks and restore), and the sync status.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: Settings,
    vault: KeyVault,
    sync: SyncManager,
    messages: Messages,
    version: String,
    onBack: () -> Unit,
    onOpenLicences: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by sync.status.collectAsStateWithLifecycle()
    var keyVersion by remember { mutableStateOf(0) }
    // Null while the key is being read or made, which takes a moment the first time.
    val keyResult by produceState<Result<String>?>(null, keyVersion) {
        value = withContext(Dispatchers.IO) { runCatching { vault.publicLine() } }
    }
    val publicKey = keyResult?.getOrNull()

    var url by rememberSaveable { mutableStateOf(settings.remoteUrl.orEmpty()) }
    var working by remember { mutableStateOf(false) }
    // A restore goes on when this screen is closed, and may still run when it is opened again.
    val restoring by sync.restoring.collectAsStateWithLifecycle()
    val busy = working || restoring
    // A restore that was still running when this screen was opened changes the address when it is done.
    var found by rememberSaveable { mutableStateOf(url) }
    LaunchedEffect(restoring) {
        val now = settings.remoteUrl.orEmpty()
        if (!restoring && url == found) url = now
        found = now
    }
    val restoreProblem by sync.restoreProblem.collectAsStateWithLifecycle()
    var restoredHere by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }

    // Whether the progress bar and the message belong to the buttons under the status, not to "Connect".
    var atStatus by remember { mutableStateOf(false) }

    // Runs one operation with the progress bar on and the buttons disabled.
    fun runOp(fromStatus: Boolean = false, block: suspend () -> Unit) {
        scope.launch {
            atStatus = fromStatus
            working = true
            try {
                block()
            } finally {
                working = false
            }
        }
    }

    // Shows what a connect attempt led to. Runs inside runOp.
    suspend fun handle(result: ConnectResult, target: String) {
        when (result) {
            ConnectResult.InvalidUrl ->
                message = "Enter the SSH URL, such as git@github.com:you/gym-data.git. An https URL does not work."
            is ConnectResult.ConfirmHostKey -> prompt = Prompt.ConfirmKey(target, result.fingerprint)
            is ConnectResult.HostKeyChanged -> prompt = Prompt.KeyChanged(target, result.pinned, result.presented)
            is ConnectResult.Compared -> when (result.state) {
                RemoteState.EMPTY, RemoteState.LOCAL_AHEAD, RemoteState.IN_SYNC ->
                    message = sync.useRemote(target) ?: "Connected"
                RemoteState.RESTORE_AVAILABLE, RemoteState.UNRELATED, RemoteState.REMOTE_AHEAD, RemoteState.DIVERGED ->
                    prompt = Prompt.Restore(target, result.state)
            }
            ConnectResult.NeedsNewHistory -> prompt = Prompt.NewHistory(target)
            is ConnectResult.Failed -> message = result.message
        }
    }

    Scaffold(
        topBar = {
            GymTopBar(title = "Settings", onBack = onBack)
        },
        snackbarHost = { MessageHost(messages) },
        contentWindowInsets = pageInsets,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .pageWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionTitle("Appearance")
            val themeMode by settings.themeMode.collectAsStateWithLifecycle()
            val modes = listOf(ThemeModes.DARK to "Dark", ThemeModes.LIGHT to "Light", ThemeModes.SYSTEM to "Auto")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                modes.forEachIndexed { i, (mode, label) ->
                    SegmentedButton(
                        selected = themeMode == mode,
                        onClick = { settings.setThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        // With large text the word needs the room of the tick, so the chosen one is bold.
                        icon = { if (textScale() < 1.3f) SegmentedButtonDefaults.Icon(active = themeMode == mode) },
                    ) { Text(label, fontWeight = if (themeMode == mode) FontWeight.Bold else null) }
                }
            }

            SectionTitle("Visits")
            VisitGapRow(settings)

            SectionTitle("Backup")
            Text(
                statusText(status, settings),
                color = if (status is SyncStatus.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (status != SyncStatus.NotSetUp) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            runOp(fromStatus = true) {
                                message = null
                                message = sync.syncNow()
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("Sync now")
                    }
                    OutlinedButton(
                        onClick = { prompt = Prompt.StopBackup },
                        enabled = !busy,
                    ) {
                        Text("Stop backup")
                    }
                }
            }
            // A restore started before this screen was opened belongs at the top, where it is seen.
            if (!restoredHere) restoreProblem?.let { RestoreProblem(it, sync) }
            if (atStatus) Outcome(working, message) else if (restoring && !working) Outcome(busy = true, message = null)

            SectionTitle("Set up backup")
            Text(
                "1. Make an empty private repository, for example on GitHub.\n" +
                    "2. Add the public key below to it as a deploy key with write access. " +
                    "On GitHub: Settings, Deploy keys, Add deploy key, and tick Allow write access.\n" +
                    "3. Enter the repository's SSH URL and press Connect.\n" +
                    "New phone? Use the repository you already have, and add this phone's key to it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("This phone's public key", style = MaterialTheme.typography.labelMedium)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SelectionContainer {
                    Text(
                        text = when {
                            publicKey != null -> publicKey
                            keyResult == null -> "Preparing this phone's key..."
                            else -> "This phone's key cannot be read. Make a new key."
                        },
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        publicKey?.let { key ->
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Public key", key))
                            // From Android 13 the system says so itself.
                            if (Build.VERSION.SDK_INT < 33) messages.say("Public key copied")
                        }
                    },
                    enabled = publicKey != null,
                ) {
                    Text("Copy public key")
                }
                TextButton(onClick = { prompt = Prompt.NewKey }, enabled = !busy) {
                    Text("Make new key")
                }
            }
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("SSH URL of the repository") },
                placeholder = { Text("git@github.com:you/gym-data.git") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth().testTag("remoteUrl"),
            )

            AccentButton(
                text = "Connect",
                onClick = {
                    val target = url
                    runOp {
                        message = null
                        handle(sync.connect(target), target)
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (restoredHere) restoreProblem?.let { RestoreProblem(it, sync) }
            if (!atStatus) Outcome(working, message)

            SectionTitle("About")
            Text("Version $version", modifier = Modifier.testTag("version"))
            Text(
                "Gym Tracker is free software under the GNU Affero General Public License, version 3.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onOpenLicences, modifier = Modifier.testTag("licences")) {
                Text("Licences")
            }
        }
    }

    when (val current = prompt) {
        null -> Unit
        is Prompt.ConfirmKey -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("Trust ${hostOf(current.target)}?") },
            text = {
                Column {
                    Text("Check that this fingerprint matches the server's published one:")
                    Text(current.fingerprint, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    val target = current.target
                    runOp {
                        sync.trust(target, current.fingerprint)
                        handle(sync.connect(target), target)
                    }
                }) { Text("Trust") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
        is Prompt.KeyChanged -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("The key of ${hostOf(current.target)} changed") },
            text = {
                Column {
                    Text(
                        "The server now presents a different key than the one you trusted. " +
                            "This can mean someone is intercepting the connection. " +
                            "Trust the new key only if you expected the server to change.",
                    )
                    Text("Trusted:", style = MaterialTheme.typography.labelMedium)
                    Text(current.pinned, fontFamily = FontFamily.Monospace)
                    Text("Presented now:", style = MaterialTheme.typography.labelMedium)
                    Text(current.presented, fontFamily = FontFamily.Monospace)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    val target = current.target
                    runOp {
                        sync.trust(target, current.presented)
                        handle(sync.connect(target), target)
                    }
                }) { Text("Trust new key") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
        is Prompt.Restore -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("Restore from backup?") },
            text = {
                Text(
                    when (current.state) {
                        RemoteState.UNRELATED ->
                            "The histories of this phone and the repository do not match. Restoring replaces the exercises and " +
                                "history on this phone. Weights that are only on this phone will not be on the list any more. " +
                                "The app keeps a copy of the current ones, but has no way to bring them back."
                        RemoteState.REMOTE_AHEAD ->
                            "The backup already contains every change saved on this phone, and may have newer ones. Restoring replaces the list " +
                                "on this phone with the newest one in the backup. The app keeps a copy of the current one, but has no " +
                                "way to bring it back."
                        RemoteState.DIVERGED ->
                            "This phone and the repository each have changes the other does not have, and the app cannot put them " +
                                "together. Restoring replaces the exercises and history on this phone. Weights that are only on this " +
                                "phone will not be on the list any more. The app keeps a copy of the current ones, but has no way to " +
                                "bring them back. To keep this phone's list instead, cancel and connect to a new empty repository."
                        else -> "This repository already has a backup. Restore it onto this phone?"
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    val target = current.target
                    val contained = current.state == RemoteState.REMOTE_AHEAD
                    runOp {
                        restoredHere = true
                        // A failure is shown from sync.restoreProblem, so it is not lost with this screen.
                        message = if (sync.restore(target, mustContainLocal = contained) == null) "Restored" else null
                    }
                }) { Text("Restore") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
        is Prompt.NewHistory -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("Start a new history?") },
            text = {
                Text(
                    "An earlier save on this phone is damaged, so this empty repository cannot take the old history. The app can start " +
                        "a new one with the list as it is now. All exercises and weights stay. If the repository you used before " +
                        "still works, you can also stay with that one.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    val target = current.target
                    runOp { message = sync.startNewHistory(target) ?: "Connected" }
                }) { Text("Start new history") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
        Prompt.StopBackup -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("Stop backup?") },
            text = { Text("New changes stay on this phone only. The repository keeps what it has. To start again, press Connect.") },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    message = null
                    scope.launch { sync.disconnect() }
                }) { Text("Stop backup") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
        Prompt.NewKey -> AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("Make a new key?") },
            text = {
                Text(
                    "The current key stops working. Backup fails until you add the new public key " +
                        "to the repository as a deploy key with write access.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    runOp {
                        val failed = withContext(Dispatchers.IO) { runCatching { vault.regenerate() }.isFailure }
                        keyVersion++
                        message = if (failed) "Could not make a new key." else "New key made. Add it to the repository."
                    }
                }) { Text("Make new key") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
    }
}

/** The progress bar while an operation runs, and what it led to, under the button that started it. */
@Composable
private fun Outcome(busy: Boolean, message: String?) {
    if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    message?.let {
        Text(it, modifier = Modifier.testTag("connectMessage").semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** Why the last restore failed. Once it was on screen it is not shown again. */
@Composable
private fun RestoreProblem(text: String, sync: SyncManager) {
    DisposableEffect(text) { onDispose { sync.restoreProblemSeen(text) } }
    Text(text, modifier = Modifier.testTag("restoreProblem").semantics { liveRegion = LiveRegionMode.Polite })
}

/** What [status] means for the data on this phone. */
private fun statusText(status: SyncStatus, settings: Settings): String {
    // A new repository starts without a last backup, so this is about the one in use.
    val noneYet = if (settings.lastSyncAt == 0L) " No backup has worked since you connected." else ""
    return when (status) {
        SyncStatus.NotSetUp ->
            // Without a last backup nothing of this phone is known to be on the remote.
            if (settings.remoteUrl == null || settings.lastSyncAt == 0L) {
                "Not set up. What you log is only on this phone, and uninstalling the app deletes it."
            } else {
                "Backup is off. Changes since the last backup are only on this phone, and uninstalling the app deletes them."
            }
        is SyncStatus.Synced ->
            if (status.atMillis > 0) {
                "Synced " + formatSyncTime(
                    OffsetDateTime.ofInstant(Instant.ofEpochMilli(status.atMillis), ZoneId.systemDefault()),
                )
            } else {
                "Synced"
            }
        SyncStatus.NothingYet -> "Connected. Nothing to back up yet."
        SyncStatus.Pending -> "Changes waiting.$noneYet"
        is SyncStatus.Failed -> status.message + noneYet
    }
}

/** "A visit ends after [5] hours": whole hours from 1 to 24, saved as soon as the number is valid. */
@Composable
private fun VisitGapRow(settings: Settings) {
    val hours by settings.visitGapHours.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf(hours.toString()) }
    val valid = text.toIntOrNull()?.let { it in 1..24 } ?: false
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("A visit ends after", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            OutlinedTextField(
                value = text,
                onValueChange = { typed ->
                    val digits = typed.filter { it.isDigit() }.take(2)
                    text = digits
                    digits.toIntOrNull()?.takeIf { it in 1..24 }?.let { settings.setVisitGapHours(it) }
                },
                singleLine = true,
                isError = !valid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
                modifier = Modifier
                    .width(72.dp)
                    .semantics { contentDescription = "Hours until a visit ends, $text" }
                    .testTag("visitGapHours"),
            )
            Text(
                if (text.toIntOrNull() == 1) "hour" else "hours",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
        if (!valid) {
            Text(
                "Enter 1 to 24",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Text(
            "Logs with less than this between them are one visit, even past midnight. " +
                "A visit counts on the day it started, and its changes stay gold until it ends.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
