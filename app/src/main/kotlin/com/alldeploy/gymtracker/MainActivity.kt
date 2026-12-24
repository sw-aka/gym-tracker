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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.alldeploy.gymtracker.ui.ExerciseScreen
import com.alldeploy.gymtracker.ui.GymTheme
import com.alldeploy.gymtracker.ui.LicencesScreen
import com.alldeploy.gymtracker.ui.ListScreen
import com.alldeploy.gymtracker.ui.SettingsScreen
import com.alldeploy.gymtracker.ui.StatsScreen
import com.alldeploy.gymtracker.ui.Tab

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

class MainActivity : ComponentActivity() {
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
    // Screens that go back to their parent; the list is the root.
    val back: (() -> Unit)? = when (val current = screen) {
        Screen.List -> null
        Screen.Stats -> ({ screen = Screen.List })
        is Screen.Exercise -> ({ screen = Screen.Stats })
        is Screen.Settings -> ({ screen = current.from })
        is Screen.Licences -> ({ screen = current.from })
    }
    BackHandler(enabled = back != null) { back?.invoke() }
    val selectTab: (Tab) -> Unit = { tab -> screen = if (tab == Tab.List) Screen.List else Screen.Stats }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true },
    ) {
        when (val current = screen) {
            Screen.List -> ListScreen(
                gym = app.gym,
                settings = app.settings,
                sync = app.sync,
                onSelectTab = selectTab,
                onOpenSettings = { screen = Screen.Settings(Screen.List) },
            )
            Screen.Stats -> StatsScreen(
                gym = app.gym,
                settings = app.settings,
                sync = app.sync,
                onSelectTab = selectTab,
                onOpenExercise = { screen = Screen.Exercise(it) },
                onOpenSettings = { screen = Screen.Settings(Screen.Stats) },
            )
            is Screen.Exercise -> ExerciseScreen(
                gym = app.gym,
                settings = app.settings,
                exerciseId = current.id,
                onBack = { screen = Screen.Stats },
                onSelectTab = selectTab,
            )
            is Screen.Settings -> SettingsScreen(
                settings = app.settings,
                vault = app.vault,
                sync = app.sync,
                onBack = { screen = current.from },
                onOpenLicences = { screen = Screen.Licences(current) },
            )
            is Screen.Licences -> LicencesScreen(onBack = { screen = current.from })
        }
    }
}
