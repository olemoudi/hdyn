package es.makensi.hdyn.ui.routes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.ModeBadge
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.TripRow
import es.makensi.hdyn.ui.components.dayLabel
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId

@androidx.compose.material3.ExperimentalMaterial3Api
@Composable
private fun Tabs(selected: Int, onSelect: (Int) -> Unit) {
    PrimaryTabRow(selectedTabIndex = selected, containerColor = MaterialTheme.colorScheme.background) {
        Tab(selected = selected == 0, onClick = { onSelect(0) }, text = { Text(stringResource(R.string.trips_tab_routes)) })
        Tab(selected = selected == 1, onClick = { onSelect(1) }, text = { Text(stringResource(R.string.trips_tab_all)) })
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TripsScreen(nav: Nav) {
    val c = LocalContext.current.container
    val analysis by c.analysis.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.tab_trips), style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(start = Spacing.l, top = Spacing.xl, bottom = Spacing.s),
        )
        Tabs(tab) { tab = it }
        if (tab == 0) {
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                item { Spacer(Modifier.height(Spacing.s)) }
                if (analysis.ready && analysis.routes.isEmpty()) {
                    item { EmptyState(Icons.Outlined.Route, stringResource(R.string.empty_routes_title), stringResource(R.string.empty_routes_body)) }
                }
                items(analysis.routes, key = { it.key }) { r -> RouteCard(r) { nav.open(Detail.RouteD(r.from.id, r.to.id)) } }
                item { Spacer(Modifier.height(Spacing.xl)) }
            }
        } else {
            val byDay = remember(analysis.knowledge) {
                analysis.knowledge.trips.sortedByDescending { it.start }
                    .groupBy { Instant.ofEpochMilli(it.start).atZone(ZoneId.systemDefault()).toLocalDate() }
            }
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l)) {
                if (analysis.ready && byDay.isEmpty()) {
                    item { EmptyState(Icons.Outlined.Route, stringResource(R.string.empty_trips_title), stringResource(R.string.empty_trips_body)) }
                }
                byDay.forEach { (_, trips) ->
                    item(key = "d" + trips.first().id) { SectionTitle(dayLabel(trips.first().start)) }
                    items(trips, key = { it.id }) { t -> TripRow(t, places) { nav.open(Detail.TripD(t.id)) } }
                }
                item { Spacer(Modifier.height(Spacing.xl)) }
            }
        }
    }
}

@Composable
private fun RouteCard(r: Route, onClick: () -> Unit) {
    val best = r.variants.filter { it.stats != null }.minByOrNull { it.stats!!.medianS }
    HCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.route_from_to, placeName(r.from), placeName(r.to)), style = MaterialTheme.typography.titleMedium)
                Text(
                    pluralStringResource(R.plurals.route_trips, r.trips.size, r.trips.size) + " · " +
                        pluralStringResource(R.plurals.route_variants, r.variants.size, r.variants.size),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (best != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(duration(best.stats!!.medianS), style = Numeric)
                    Text(stringResource(R.string.route_best_median), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) { r.variants.forEach { ModeBadge(it.mode, size = 28) } }
        if (r.comparisons.any { it.consistent }) {
            Text(stringResource(R.string.route_has_winner), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
        }
    }
}
