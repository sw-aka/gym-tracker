package com.alldeploy.gymtracker.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The short messages at the bottom of a page. They belong to the app, not to a page, so a message
 * and its Undo are still there when another page is opened.
 */
class Messages(private val scope: CoroutineScope) {
    internal val host = SnackbarHostState()
    private var job: Job? = null
    private var error: Job? = null

    /** Shows the last message with an Undo again, while that message has not had its time. */
    private var again: (() -> Unit)? = null

    /** Shows one message at a time: a new one replaces the one on screen, but waits for an error. */
    fun say(message: String, undo: (() -> Unit)? = null) {
        job?.cancel()
        val failed = error
        again = if (undo == null) null else ({ say(message, undo) })
        job = scope.launch {
            failed?.join()
            val result = host.showSnackbar(
                message = message,
                actionLabel = if (undo == null) null else "Undo",
                duration = if (undo == null) SnackbarDuration.Short else SnackbarDuration.Long,
            )
            again = null
            if (result == SnackbarResult.ActionPerformed) undo?.invoke()
        }
    }

    /**
     * Shows [problem], if there is one, for its full time: only a later problem replaces it. An Undo
     * that was on screen comes back after it.
     */
    fun tell(problem: String?) {
        if (problem == null) return
        job?.cancel()
        error?.cancel()
        error = scope.launch { host.showSnackbar(problem, duration = SnackbarDuration.Short) }
        again?.invoke()
    }
}

@Composable
internal fun rememberMessages(): Messages {
    val scope = rememberCoroutineScope()
    return remember(scope) { Messages(scope) }
}

/** Shows [messages] over the bottom of a page's Scaffold, above the keyboard. */
@Composable
internal fun MessageHost(messages: Messages) {
    SnackbarHost(messages.host, Modifier.windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBars)))
}
