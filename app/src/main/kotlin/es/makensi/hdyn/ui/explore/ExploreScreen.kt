package es.makensi.hdyn.ui.explore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Measure
import es.makensi.hdyn.core.analysis.SavedView
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.data.MAX_VIEWS
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.ScreenTitle
import es.makensi.hdyn.ui.map.TripsMapCard
import es.makensi.hdyn.ui.map.drawnPlaces
import es.makensi.hdyn.ui.theme.Spacing

/** Every route takes a different time, so the first question over all of them is where the time goes. */
private val START = TripView(measure = Measure.TOTAL)

/** All trips on the map, and any question about them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExploreScreen(nav: Nav) {
    val c = LocalContext.current.container
    val analysis by c.analysis.collectAsState()
    val settings by c.settings.flow.collectAsState()
    val state = rememberExploreState(Scope.ALL, START)
    val data by exploreData(state.view, analysis)
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    var naming by rememberSaveable { mutableStateOf(false) }
    val saved = settings.views.firstOrNull { it.view == state.view }

    WithFilters(state, data?.explored?.trips?.size, analysis.knowledge.places) {
        BackHandler(enabled = state.views.size > 1) { state.undo() }

        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            item(key = "title") {
                ScreenTitle(stringResource(R.string.tab_explore)) {
                    if (saved != null) IconButton(onClick = { c.edit("view removed") { this.settings.update { s -> s.copy(views = s.views - saved) } } }) {
                        Icon(Icons.Outlined.BookmarkRemove, stringResource(R.string.view_delete, saved.name))
                    } else IconButton(onClick = { naming = true }, enabled = state.view != START) { Icon(Icons.Outlined.BookmarkAdd, stringResource(R.string.view_save)) }
                }
            }
            val d = data
            if (d != null && analysis.knowledge.trips.isEmpty()) {
                item { EmptyState(Icons.Outlined.Route, stringResource(R.string.empty_trips_title), stringResource(R.string.empty_trips_body)) }
                return@LazyColumn
            }
            if (settings.views.isNotEmpty()) item(key = "views") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    settings.views.forEach { s -> FilterChip(selected = s == saved, onClick = { state.reset(if (s == saved) START else s.view) }, label = { Text(s.name) }) }
                }
            }
            item(key = "filters") { FilterBar(state, places) }
            if (d == null) return@LazyColumn
            item(key = "map") {
                val ends = remember(d) { d.explored.trips.flatMap { listOf(it.fromPlace, it.toPlace) }.toSet() }
                TripsMapCard(
                    d.view, d.drawn, drawnPlaces(places.values.filter { it.id in ends && !it.ignored && Places.isKnown(it) }),
                    onPlace = { nav.open(Detail.PlaceD(it)) }, onLine = { nav.open(lineTarget(it)) },
                )
            }
            item(key = "chart") { ChartCard(state, d, places, nav) }
            exploreTrips(state, d, places, nav)
            item { Spacer(Modifier.height(Spacing.xl)) }
        }
        if (naming) {
            var name by rememberSaveable { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { naming = false },
                title = { Text(stringResource(R.string.view_save)) },
                text = { OutlinedTextField(name, { name = it.take(30) }, singleLine = true, label = { Text(stringResource(R.string.place_name)) }) },
                confirmButton = {
                    TextButton(enabled = name.isNotBlank(), onClick = {
                        naming = false
                        val v = SavedView(name.trim(), state.view)
                        c.edit("view saved") { this.settings.update { s -> s.copy(views = (s.views.filter { it.name != v.name } + v).takeLast(MAX_VIEWS)) } }
                    }) { Text(stringResource(R.string.view_save)) }
                },
                dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}
