package es.makensi.hdyn.ui

import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Route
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import es.makensi.hdyn.container
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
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

enum class Tab { HOME, ACTIVITY, EXPLORE, TRIPS, PLACES }

/** Detail screens over the tabs; a plain stack, popped by back. */
sealed interface Detail {
    /** Names the screen's saved state (scroll, sub-tab, filters) while it is in the stack. */
    val key: String

    data class TripD(val id: String) : Detail { override val key get() = "trip:$id" }
    data class RouteD(val from: String, val to: String) : Detail { override val key get() = "route:$from>$to" }
    data object Diagnostics : Detail { override val key get() = "diagnostics" }
    data object Backup : Detail { override val key get() = "backup" }
    data object Storage : Detail { override val key get() = "storage" }
    data object News : Detail { override val key get() = "news" }
    data object Updates : Detail { override val key get() = "updates" }
    data class PlaceD(val id: String) : Detail { override val key get() = "place:$id" }
    data object Settings : Detail { override val key get() = "settings" }
    data object Steps : Detail { override val key get() = "steps" }
}

/** The detail whose [Detail.key] is [key]; null for one this version does not have. */
private fun detailOf(key: String): Detail? = when (key.substringBefore(':')) {
    "trip" -> Detail.TripD(key.substringAfter(':'))
    "place" -> Detail.PlaceD(key.substringAfter(':'))
    "route" -> key.substringAfter(':').split('>').takeIf { it.size == 2 }?.let { (a, b) -> Detail.RouteD(a, b) }
    else -> listOf(Detail.Diagnostics, Detail.Backup, Detail.Updates, Detail.Storage, Detail.News, Detail.Settings, Detail.Steps).firstOrNull { it.key == key }
}

class Nav(tabs: List<Tab> = listOf(Tab.HOME), details: List<Detail> = emptyList()) {
    val stack = mutableStateListOf<Detail>().apply { addAll(details) }
    /** The tabs gone through, the one on screen last; Home is always the first, where "back" leaves the app. */
    var tabs by mutableStateOf(tabs)
        private set
    val tab: Tab get() = tabs.last()

    fun open(d: Detail) { stack += d }
    fun openTab(t: Tab) { stack.clear(); tabs = if (t == Tab.HOME) listOf(t) else tabs - t + t }
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else if (tabs.size > 1) tabs = tabs.dropLast(1) }

    companion object {
        val Saver = listSaver<Nav, String>(
            save = { n -> listOf(n.tabs.joinToString(",") { it.name }) + n.stack.map { it.key } },
            restore = { l -> Nav(l[0].split(',').map(Tab::valueOf), l.drop(1).mapNotNull(::detailOf)) },
        )
    }
}

/** One screen: [id] tells apart two visits to the same detail, each with its own state. */
private data class Shown(val id: String, val tab: Tab?, val detail: Detail?)

@Composable
fun HdynRoot() {
    val nav = rememberSaveable(saver = Nav.Saver) { Nav() }
    val tab = nav.tab
    // A point shared into HDYN is handled by the Places screen: go there.
    val shared by LocalContext.current.container.sharedPoints.flow.collectAsState()
    LaunchedEffect(shared) { if (shared != null) nav.openTab(Tab.PLACES) }
    val openRoute = LocalContext.current.container.openRoute
    val route by openRoute.collectAsState()
    LaunchedEffect(route) {
        val ends = route?.split('>')?.takeIf { it.size == 2 } ?: return@LaunchedEffect
        nav.stack.clear(); nav.open(Detail.RouteD(ends[0], ends[1])); openRoute.value = null
    }
    BackHandler(enabled = nav.stack.isNotEmpty() || nav.tabs.size > 1) { nav.back() }

    // Each screen keeps its state (scroll, filters, map) while another one covers it; a closed detail forgets it.
    val saved = rememberSaveableStateHolder()
    val ids = nav.stack.mapIndexed { i, d -> "$i:${d.key}" }
    var open by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(ids) { (open - ids.toSet()).forEach { saved.removeState(it); KeptScreens.close(it) }; open = ids }

    val top = nav.stack.lastOrNull()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        // Detail screens bring their own TopAppBar, which already pads for the status bar.
        contentWindowInsets = if (top == null) ScaffoldDefaults.contentWindowInsets else WindowInsets.navigationBars,
        bottomBar = {
            if (top == null) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    item(Tab.HOME, tab, Icons.Outlined.Home, R.string.tab_home) { nav.openTab(it) }
                    item(Tab.ACTIVITY, tab, Icons.AutoMirrored.Outlined.DirectionsRun, R.string.tab_activity) { nav.openTab(it) }
                    item(Tab.EXPLORE, tab, Icons.Outlined.Map, R.string.tab_explore) { nav.openTab(it) }
                    item(Tab.TRIPS, tab, Icons.Outlined.Route, R.string.tab_trips) { nav.openTab(it) }
                    item(Tab.PLACES, tab, Icons.Outlined.Place, R.string.tab_places) { nav.openTab(it) }
                }
            }
        },
    ) { padding ->
        val sides = LocalLayoutDirection.current
        val room = PaddingValues(padding.calculateStartPadding(sides), padding.calculateTopPadding(), padding.calculateEndPadding(sides), padding.calculateBottomPadding())
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = if (top != null) Shown(ids.last(), null, top) else Shown("tab:$tab", tab, null),
                transitionSpec = { fadeIn(Motion.standard()) togetherWith fadeOut(Motion.standard()) },
                label = "screen",
            ) { shown ->
                // A screen on its way out keeps its room: with the bar gone a list near its end would grow, move, and be
                // saved moved.
                val own = remember(shown.id) { arrayOf(room) }
                if ((shown.tab != null) == (top == null)) own[0] = room
                Box(Modifier.fillMaxSize().padding(own[0])) { saved.SaveableStateProvider(shown.id) { CompositionLocalProvider(LocalKept provides remember(shown.id) { KeptScreens.of(shown.id) }) { when (val target = shown.tab ?: shown.detail!!) {
                    Tab.HOME -> HomeScreen(nav)
                    Tab.ACTIVITY -> es.makensi.hdyn.ui.activity.ActivityScreen(nav)
                    Tab.EXPLORE -> es.makensi.hdyn.ui.explore.ExploreScreen(nav)
                    Tab.TRIPS -> TripsScreen(nav)
                    Tab.PLACES -> PlacesScreen(nav)
                    is Detail.TripD -> TripDetailScreen(target.id, onBack = nav::back)
                    is Detail.RouteD -> RouteDetailScreen(target.from, target.to, nav)
                    Detail.Settings -> SettingsScreen(nav)
                    Detail.Steps -> es.makensi.hdyn.ui.steps.StepsScreen(onBack = nav::back)
                    is Detail.PlaceD -> es.makensi.hdyn.ui.places.PlaceDetailScreen(target.id, nav)
                    Detail.Backup -> es.makensi.hdyn.ui.settings.BackupScreen(onBack = nav::back)
                    Detail.Storage -> es.makensi.hdyn.ui.settings.StorageScreen(onBack = nav::back)
                    Detail.News -> es.makensi.hdyn.ui.settings.ChangelogScreen(onBack = nav::back)
                    Detail.Updates -> es.makensi.hdyn.ui.settings.UpdatesScreen(onBack = nav::back)
                    Detail.Diagnostics -> es.makensi.hdyn.ui.settings.DiagnosticsRoute(onBack = nav::back)
                } } } }
            }
        }
    }
}

private const val LABEL_SP = 12
/** The widest tab name at [LABEL_SP], selected (bold). */
private const val LONGEST_LABEL_DP = 54f

@Composable
private fun androidx.compose.foundation.layout.RowScope.item(
    t: Tab, current: Tab, icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onSelect: (Tab) -> Unit,
) {
    NavigationBarItem(
        selected = t == current,
        onClick = { onSelect(t) },
        icon = { Icon(icon, contentDescription = null) },
        // Five names share the width: large text grows as far as "Actividad" still fits.
        label = {
            // Material leaves 8 dp between items and 4 at each side of a label.
            val room = ((LocalConfiguration.current.screenWidthDp - 8 * (Tab.entries.size - 1)) / Tab.entries.size - 8) / LONGEST_LABEL_DP
            val scale = LocalDensity.current.fontScale
            Text(stringResource(label), maxLines = 1, softWrap = false, letterSpacing = 0.sp, fontSize = LABEL_SP.sp * (minOf(scale, room.coerceIn(0.8f, 1.4f)) / scale))
        },
    )
}
