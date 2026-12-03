package com.alldeploy.gymtracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alldeploy.gymtracker.SyncStatus
import com.alldeploy.gymtracker.core.Period

/** The colours of the list, the history and the stats. */
internal class ListColors(
    val text: Color,
    val best: Color,
    val muted: Color,
    val faint: Color,
    val line: Color,
    val gold: Color,
    val glowAlpha: Float,
)

private val DarkList = ListColors(
    text = Color(0xFFEDEAE3), best = Color(0xFF6F7A86), muted = Color(0xFFA3ABB5),
    faint = Color(0xFF55606B), line = Color(0xFF2A323B), gold = Color(0xFFF4B942), glowAlpha = 0.45f,
)
private val LightList = ListColors(
    text = Color(0xFF171B20), best = Color(0xFF8A939C), muted = Color(0xFF55606B),
    faint = Color(0xFFA7AFB7), line = Color(0xFFCBD2D9), gold = Color(0xFFB07A00), glowAlpha = 0.22f,
)

@Composable
internal fun listColors(): ListColors = if (gymColors.isDark) DarkList else LightList

/** The two main pages. */
enum class Tab { List, Stats }

/**
 * The bar at the bottom that switches between the list and the stats. Pressing the page that is
 * already selected also calls [onSelect], which takes an exercise's page back to the stats.
 */
@Composable
fun GymNavBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val colors = listColors()
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = colors.gold,
        selectedTextColor = colors.text,
        indicatorColor = colors.gold.copy(alpha = 0.2f),
        unselectedIconColor = colors.muted,
        unselectedTextColor = colors.muted,
    )
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        NavigationBarItem(
            selected = selected == Tab.List,
            onClick = { onSelect(Tab.List) },
            icon = { Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, contentDescription = null) },
            label = { Text("List") },
            colors = itemColors,
            modifier = Modifier.testTag("nav-list"),
        )
        NavigationBarItem(
            selected = selected == Tab.Stats,
            onClick = { onSelect(Tab.Stats) },
            icon = { Icon(Icons.AutoMirrored.Outlined.ShowChart, contentDescription = null) },
            label = { Text("Stats") },
            colors = itemColors,
            modifier = Modifier.testTag("nav-stats"),
        )
    }
}

/** The backup state as an icon; tapping it opens the settings, where backup is set up. */
@Composable
internal fun SyncIcon(status: SyncStatus, colors: ListColors, onClick: () -> Unit) {
    val (icon, label, tint) = when (status) {
        SyncStatus.NotSetUp -> Triple(Icons.Outlined.CloudOff, "Sync: not set up", colors.faint)
        is SyncStatus.Synced -> Triple(Icons.Outlined.CloudDone, "Sync: synced", colors.muted)
        SyncStatus.Pending -> Triple(Icons.Outlined.CloudUpload, "Sync: changes waiting", gymColors.accent)
        is SyncStatus.Failed -> Triple(Icons.Outlined.ErrorOutline, "Sync: error", MaterialTheme.colorScheme.error)
    }
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = tint) }
}

/** A quiet heading in capitals over a group. */
internal val sectionStyle = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 0.6.sp)

/**
 * A quiet menu for a period: grey words with a small arrow right after them. [words] turns
 * the period into what is shown, such as "Change in 4 weeks".
 */
@Composable
internal fun PeriodMenu(
    selected: Period,
    onSelect: (Period) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    words: (Period) -> String = { it.label },
) {
    val colors = listColors()
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = true }
                .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                .testTag(tag),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                words(selected),
                style = TextStyle(fontFamily = Barlow, fontWeight = FontWeight.Medium, fontSize = 13.5.sp),
                color = colors.muted,
            )
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.padding(start = 2.dp).size(16.dp),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Period.entries.forEach { period ->
                val on = period == selected
                DropdownMenuItem(
                    text = {
                        Text(
                            period.label,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (on) colors.gold else colors.text,
                        )
                    },
                    trailingIcon = if (on) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.gold) }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        onSelect(period)
                    },
                )
            }
        }
    }
}
