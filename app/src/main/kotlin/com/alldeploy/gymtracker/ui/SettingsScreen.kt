package com.alldeploy.gymtracker.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alldeploy.gymtracker.ConnectResult
import com.alldeploy.gymtracker.KeyVault
import com.alldeploy.gymtracker.Settings
import com.alldeploy.gymtracker.SyncManager
import com.alldeploy.gymtracker.SyncStatus
import com.alldeploy.gymtracker.git.RemoteState
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A question the user must answer before a connect can go on. */
private sealed interface Prompt {
    // Each prompt remembers the URL it was raised for, so the answer always applies to that host.
    data class ConfirmKey(val target: String, val fingerprint: String) : Prompt
    data class KeyChanged(val target: String, val pinned: String, val presented: String) : Prompt
    data class Restore(val target: String, val unrelated: Boolean, val locked: Boolean = false) : Prompt
    data object NewKey : Prompt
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

    var url by remember { mutableStateOf(settings.remoteUrl.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }

    // Runs one operation with the progress bar on and the buttons disabled.
    fun runOp(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    // Shows what a connect attempt led to. Runs inside runOp.
    suspend fun handle(result: ConnectResult, target: String) {
        when (result) {
            ConnectResult.InvalidUrl ->
                message = "Enter an SSH git URL such as git@github.com:you/gym-data.git"
            is ConnectResult.ConfirmHostKey -> prompt = Prompt.ConfirmKey(target, result.fingerprint)
            is ConnectResult.HostKeyChanged -> prompt = Prompt.KeyChanged(target, result.pinned, result.presented)
            is ConnectResult.Compared -> when (result.state) {
                RemoteState.EMPTY, RemoteState.LOCAL_AHEAD, RemoteState.IN_SYNC ->
                    message = sync.useRemote(target) ?: "Connected"
                RemoteState.RESTORE_AVAILABLE -> prompt = Prompt.Restore(target, unrelated = false)
                RemoteState.UNRELATED -> prompt = Prompt.Restore(target, unrelated = true)
                RemoteState.REMOTE_AHEAD, RemoteState.DIVERGED ->
                    message = "The remote has changes this phone does not have. This version cannot merge them."
            }
            ConnectResult.RestoreLocked -> prompt = Prompt.Restore(target, unrelated = true, locked = true)
            is ConnectResult.Failed -> message = result.message
        }
    }

    Scaffold(
        topBar = {
            GymTopBar(title = "Settings", onBack = onBack)
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionTitle("Appearance")
            val themeMode by settings.themeMode.collectAsStateWithLifecycle()
            val modes = listOf(ThemeModes.DARK to "Dark", ThemeModes.LIGHT to "Light", ThemeModes.SYSTEM to "System")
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
                    ) { Text(label) }
                }
            }

            SectionTitle("Visits")
            VisitGapRow(settings)

            SectionTitle("Backup")
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Remote URL") },
                placeholder = { Text("git@github.com:you/gym-data.git") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("remoteUrl"),
            )

            SectionTitle("Public key")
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        publicKey?.let { key ->
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Public key", key))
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
            Text(
                "Add this to the remote repository as a deploy key with write access.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            message?.let {
                Text(it, modifier = Modifier.testTag("connectMessage"))
            }

            SectionTitle("Status")
            Text(statusText(status))
            if (status != SyncStatus.NotSetUp) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            runOp { message = sync.syncNow() }
                        },
                        enabled = !busy,
                    ) {
                        Text("Sync now")
                    }
                    OutlinedButton(
                        onClick = { sync.disconnect() },
                        enabled = !busy,
                    ) {
                        Text("Stop backup")
                    }
                }
            }

            SectionTitle("About")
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
            title = { Text("Trust this server?") },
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
            title = { Text("Server key changed") },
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
                    if (current.locked) {
                        "The list on this phone is damaged and cannot be opened. Restoring puts the backup in its place. " +
                            "Weights saved only on this phone will not be in the restored list. The damaged data is " +
                            "set aside on this phone, not deleted, but the app cannot show it."
                    } else if (current.unrelated) {
                        "The remote has a different history. Restoring replaces the exercises and history on this phone. " +
                            "The current ones are kept aside in app storage, not deleted."
                    } else {
                        "The remote already has history. Restore it onto this phone?"
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    val target = current.target
                    runOp {
                        message = sync.restore(target) ?: "Restored"
                    }
                }) { Text("Restore") }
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
                    "The current key stops working. Backup pauses until the new public key " +
                        "is added to the remote as a deploy key.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    prompt = null
                    runOp {
                        val failed = withContext(Dispatchers.IO) { runCatching { vault.regenerate() }.isFailure }
                        keyVersion++
                        message = if (failed) "Could not make a new key." else "New key made. Add it to the remote."
                    }
                }) { Text("Make new key") }
            },
            dismissButton = {
                TextButton(onClick = { prompt = null }) { Text("Cancel") }
            },
        )
    }
}

/** One line describing [status]. */
private fun statusText(status: SyncStatus): String = when (status) {
    SyncStatus.NotSetUp -> "Not set up"
    is SyncStatus.Synced ->
        if (status.atMillis > 0) {
            "Synced " + formatSyncTime(
                OffsetDateTime.ofInstant(Instant.ofEpochMilli(status.atMillis), ZoneId.systemDefault()),
            )
        } else {
            "Synced"
        }
    SyncStatus.Pending -> "Changes waiting"
    is SyncStatus.Failed -> status.message
}

/** "A visit ends after [5] hours": whole hours from 1 to 24, saved as soon as the number is valid. */
@Composable
private fun VisitGapRow(settings: Settings) {
    val hours by settings.visitGapHours.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf(hours.toString()) }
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
                isError = text.toIntOrNull()?.let { it !in 1..24 } ?: true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
                modifier = Modifier.width(72.dp).testTag("visitGapHours"),
            )
            Text(
                "hours",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 10.dp),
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
