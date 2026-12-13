package app.grimoire.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.grimoire.MainViewModel
import app.grimoire.Tab

/**
 * Width classes of the window (Material's breakpoints), followed in both orientations:
 * compact under 600 dp (a phone held upright, a Fold folded), medium up to 840 dp (a phone on its
 * side, a Fold 6 opened), expanded beyond (a Fold 8 opened, a tablet).
 */
enum class WindowWidth { COMPACT, MEDIUM, EXPANDED }

@Composable
fun windowWidth(): WindowWidth {
    val dp = LocalConfiguration.current.screenWidthDp
    return when {
        dp >= 840 -> WindowWidth.EXPANDED
        dp >= 600 -> WindowWidth.MEDIUM
        else -> WindowWidth.COMPACT
    }
}

/** Width of the series shown next to the home screen on an expanded window. */
val SidePaneWidth = 400.dp

private val Tab.icon: ImageVector
    get() = when (this) {
        Tab.LIBRARY -> Icons.AutoMirrored.Filled.MenuBook
        Tab.DISCOVER -> Icons.Default.Explore
        Tab.SEARCH -> Icons.Default.Search
        Tab.SETTINGS -> Icons.Default.Tune
    }

/**
 * The home screen's frame: destinations in a bar at the bottom on a compact window, in a rail on
 * the left otherwise; on an expanded window the series picked shows on the right ([side]).
 */
@Composable
fun HomeFrame(vm: MainViewModel, side: (@Composable () -> Unit)?, content: @Composable () -> Unit) {
    val width = windowWidth()
    if (width == WindowWidth.COMPACT) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = vm.tab == t, onClick = { vm.tab = t },
                            icon = { Icon(t.icon, null) },
                            label = { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) { content() }
        }
        return
    }
    Scaffold { padding ->
        Row(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            NavigationRail(windowInsets = WindowInsets(0), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Tab.entries.forEach { t ->
                    NavigationRailItem(
                        selected = vm.tab == t, onClick = { vm.tab = t },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            if (side != null) {
                VerticalDivider()
                Box(Modifier.width(SidePaneWidth).fillMaxHeight()) { side() }
            }
        }
    }
}
