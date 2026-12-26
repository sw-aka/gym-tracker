package com.alldeploy.gymtracker.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The notices of the bundled libraries and font, then the licence of the app itself. */
@Composable
fun LicencesScreen(messages: Messages, onBack: () -> Unit) {
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            listOf("THIRD-PARTY-NOTICES.txt", "LICENSE.txt").flatMap { readParagraphs(context, it) }
        }
    }
    Scaffold(
        topBar = { GymTopBar(title = "Licences", onBack = onBack) },
        snackbarHost = { MessageHost(messages) },
        contentWindowInsets = pageInsets,
    ) { padding ->
        SelectionContainer {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).pageWidth().testTag("licenceText"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(paragraphs) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** The paragraphs of a bundled text file, or none when this build does not have the file. */
private fun readParagraphs(context: Context, name: String): List<String> {
    if (name !in context.assets.list("").orEmpty()) return emptyList()
    return context.assets.open(name).bufferedReader().use { it.readText() }
        .split(Regex("\n\\s*\n"))
        .map { unwrap(it.lines()) }
        .filter { it.isNotBlank() }
}

/**
 * Joins lines that were broken to fit a wide page, so they wrap to the screen instead. A line
 * after a short one stays on its own: that is a list or a heading. Ruled lines are left out.
 */
private fun unwrap(lines: List<String>): String = buildString {
    var previous = 0
    for (line in lines.map { it.trim() }.filterNot { it.isEmpty() || it.all { c -> c == '=' } }) {
        val continues = previous >= FULL_LINE && line[0].isLetterOrDigit() && FIELDS.none { line.startsWith(it) }
        if (isNotEmpty()) append(if (continues) ' ' else '\n')
        append(line)
        previous = line.length
    }
}

private const val FULL_LINE = 55
private val FIELDS = listOf("Copyright", "Licence:", "Source:")
