package com.alldeploy.gymtracker

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alldeploy.gymtracker.ui.isDarkTheme
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.alldeploy.gymtracker.ui.ExerciseScreen
import com.alldeploy.gymtracker.ui.GymTheme
import com.alldeploy.gymtracker.ui.LicencesScreen
import com.alldeploy.gymtracker.ui.ListScreen
import com.alldeploy.gymtracker.ui.PendingLog
import com.alldeploy.gymtracker.ui.SettingsScreen
import com.alldeploy.gymtracker.ui.StatsScreen
import com.alldeploy.gymtracker.ui.Tab
import com.alldeploy.gymtracker.ui.rememberMessages

/**
 * The screens of the app. The list and the stats are the two pages of the bottom bar. Back goes
 * Exercise -> Stats -> List, Licences -> Settings, and Settings -> the page it was opened from.
 */
sealed interface Screen {
    data object List : Screen
    data object Stats : Screen
    data class Exercise(val id: String) : Screen
    data class Settings(val from: Screen) : Screen
    data class Licences(val from: Settings) : Screen
}

/** The name a page's scroll position is kept under. */
private fun Screen.key(): String = when (this) {
    Screen.List -> "list"
    Screen.Stats -> "stats"
    is Screen.Exercise -> "exercise:$id"
    is Screen.Settings -> "settings"
    is Screen.Licences -> "licences"
}

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        (application as GymApp).sync.onAppOpened()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val mode by (application as GymApp).settings.themeMode.collectAsStateWithLifecycle()
            val dark = isDarkTheme(mode)
            // Status and navigation bar icons must contrast with the app's theme, not the system's.
            DisposableEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            GymTheme(mode) {
                Surface(color = MaterialTheme.colorScheme.background) { AppRoot() }
            }
        }
    }

}

/** Holds the current screen and routes between screens. */
@Composable
fun AppRoot() {
    val app = LocalContext.current.applicationContext as GymApp
    var screen by remember { mutableStateOf<Screen>(Screen.List) }
    // Keeps the scroll position of a page while another one is shown.
    val pages = rememberSaveableStateHolder()
    val messages = rememberMessages()
    val pending = remember { mutableStateListOf<PendingLog>() }

    // Leaves an inner screen for good, so it starts at the top the next time it is opened.
    fun leave(inner: Screen, next: Screen) {
        pages.removeState(inner.key())
        screen = next
    }
    // Screens that go back to their parent; the list is the root.
    val back: (() -> Unit)? = when (val current = screen) {
        Screen.List -> null
        Screen.Stats -> ({ screen = Screen.List })
        is Screen.Exercise -> ({ leave(current, Screen.Stats) })
        is Screen.Settings -> ({ leave(current, current.from) })
        is Screen.Licences -> ({ leave(current, current.from) })
    }
    BackHandler(enabled = back != null) { back?.invoke() }
    val selectTab: (Tab) -> Unit = { tab ->
        val next = if (tab == Tab.List) Screen.List else Screen.Stats
        val from = screen
        if (from is Screen.Exercise) leave(from, next) else screen = next
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true },
    ) {
        val current = screen
        pages.SaveableStateProvider(current.key()) {
            when (current) {
                Screen.List -> ListScreen(
                    gym = app.gym,
                    settings = app.settings,
                    sync = app.sync,
                    messages = messages,
                    pending = pending,
                    onSelectTab = selectTab,
                    onOpenSettings = { screen = Screen.Settings(Screen.List) },
                )
                Screen.Stats -> StatsScreen(
                    gym = app.gym,
                    settings = app.settings,
                    sync = app.sync,
                    messages = messages,
                    onSelectTab = selectTab,
                    onOpenExercise = { screen = Screen.Exercise(it) },
                    onOpenSettings = { screen = Screen.Settings(Screen.Stats) },
                )
                is Screen.Exercise -> ExerciseScreen(
                    gym = app.gym,
                    settings = app.settings,
                    exerciseId = current.id,
                    messages = messages,
                    onBack = { leave(current, Screen.Stats) },
                    onSelectTab = selectTab,
                )
                is Screen.Settings -> SettingsScreen(
                    settings = app.settings,
                    vault = app.vault,
                    sync = app.sync,
                    messages = messages,
                    version = app.versionName,
                    onBack = { leave(current, current.from) },
                    onOpenLicences = { screen = Screen.Licences(current) },
                )
                is Screen.Licences -> LicencesScreen(messages, onBack = { leave(current, current.from) })
            }
        }
    }
}
