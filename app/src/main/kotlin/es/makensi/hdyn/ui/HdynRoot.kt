package es.makensi.hdyn.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import es.makensi.hdyn.container
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.ui.home.HomeScreen
import es.makensi.hdyn.ui.places.PlacesScreen
import es.makensi.hdyn.ui.routes.RouteDetailScreen
import es.makensi.hdyn.ui.routes.TripsScreen
import es.makensi.hdyn.ui.settings.SettingsScreen
import es.makensi.hdyn.ui.theme.Motion
import es.makensi.hdyn.ui.trip.TripDetailScreen

enum class Tab { HOME, EXPLORE, TRIPS, PLACES, SETTINGS }

/** Detail screens over the tabs; a plain stack, popped by back. */
sealed interface Detail {
    /** Names the screen's saved state (scroll, sub-tab, filters) while it is in the stack. */
    val key: String

    data class TripD(val id: String) : Detail { override val key get() = "trip:$id" }
    data class RouteD(val from: String, val to: String) : Detail { override val key get() = "route:$from>$to" }
    data object Diagnostics : Detail { override val key get() = "diagnostics" }
    data object Backup : Detail { override val key get() = "backup" }
    data object Updates : Detail { override val key get() = "updates" }
    data class PlaceD(val id: String) : Detail { override val key get() = "place:$id" }
    data object Steps : Detail { override val key get() = "steps" }
}

class Nav {
    val stack = mutableStateListOf<Detail>()
    fun open(d: Detail) { stack += d }
    /** Set by the root: a detail or Home sends the user to another tab. */
    var openTab: (Tab) -> Unit = {}
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
}

@Composable
fun HdynRoot() {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val nav = remember { Nav() }
    nav.openTab = { nav.stack.clear(); tab = it }
    // A point shared into HDYN is handled by the Places screen: go there.
    val shared by LocalContext.current.container.sharedPoints.flow.collectAsState()
    LaunchedEffect(shared) { if (shared != null) { nav.stack.clear(); tab = Tab.PLACES } }
    val openRoute = LocalContext.current.container.openRoute
    val route by openRoute.collectAsState()
    LaunchedEffect(route) {
        val ends = route?.split('>')?.takeIf { it.size == 2 } ?: return@LaunchedEffect
        nav.stack.clear(); nav.open(Detail.RouteD(ends[0], ends[1])); openRoute.value = null
    }
    BackHandler(enabled = nav.stack.isNotEmpty()) { nav.back() }
    BackHandler(enabled = nav.stack.isEmpty() && tab != Tab.HOME) { tab = Tab.HOME }

    // Each screen keeps its scroll and sub-tab while another one covers it; a closed detail forgets them.
    val saved = rememberSaveableStateHolder()
    var open by remember { mutableStateOf(emptySet<String>()) }
    val stackKeys = nav.stack.map { it.key }.toSet()
    LaunchedEffect(stackKeys) { (open - stackKeys).forEach(saved::removeState); open = stackKeys }

    val top = nav.stack.lastOrNull()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        // Detail screens bring their own TopAppBar, which already pads for the status bar.
        contentWindowInsets = if (top == null) ScaffoldDefaults.contentWindowInsets else WindowInsets.navigationBars,
        bottomBar = {
            if (top == null) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    item(Tab.HOME, tab, Icons.Outlined.Home, R.string.tab_home) { tab = it }
                    item(Tab.EXPLORE, tab, Icons.Outlined.Map, R.string.tab_explore) { tab = it }
                    item(Tab.TRIPS, tab, Icons.Outlined.Route, R.string.tab_trips) { tab = it }
                    item(Tab.PLACES, tab, Icons.Outlined.Place, R.string.tab_places) { tab = it }
                    item(Tab.SETTINGS, tab, Icons.Outlined.Settings, R.string.tab_settings) { tab = it }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            AnimatedContent(
                targetState = top ?: tab,
                transitionSpec = { fadeIn(Motion.standard()) togetherWith fadeOut(Motion.standard()) },
                label = "screen",
            ) { target ->
                saved.SaveableStateProvider(if (target is Detail) target.key else "tab:$target") { when (target) {
                    Tab.HOME -> HomeScreen(nav)
                    Tab.EXPLORE -> es.makensi.hdyn.ui.explore.ExploreScreen(nav)
                    Tab.TRIPS -> TripsScreen(nav)
                    Tab.PLACES -> PlacesScreen(nav)
                    Tab.SETTINGS -> SettingsScreen(nav)
                    is Detail.TripD -> TripDetailScreen(target.id, onBack = nav::back)
                    is Detail.RouteD -> RouteDetailScreen(target.from, target.to, nav)
                    Detail.Steps -> es.makensi.hdyn.ui.steps.StepsScreen(onBack = nav::back)
                    is Detail.PlaceD -> es.makensi.hdyn.ui.places.PlaceDetailScreen(target.id, nav)
                    Detail.Backup -> es.makensi.hdyn.ui.settings.BackupScreen(onBack = nav::back)
                    Detail.Updates -> es.makensi.hdyn.ui.settings.UpdatesScreen(onBack = nav::back)
                    Detail.Diagnostics -> es.makensi.hdyn.ui.settings.DiagnosticsRoute(onBack = nav::back)
                } }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.item(
    t: Tab, current: Tab, icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onSelect: (Tab) -> Unit,
) {
    NavigationBarItem(
        selected = t == current,
        onClick = { onSelect(t) },
        icon = { Icon(icon, contentDescription = null) },
        label = { Text(stringResource(label), maxLines = 1) },
    )
}
