package es.makensi.hdyn.ui.explore

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.R
import es.makensi.hdyn.core.analysis.Direction
import es.makensi.hdyn.core.analysis.Explore
import es.makensi.hdyn.core.analysis.GroupBy
import es.makensi.hdyn.core.analysis.Measure
import es.makensi.hdyn.core.analysis.TripGroup
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.TripRow
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.modeLabel
import es.makensi.hdyn.ui.components.modeName
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.tripDay
import es.makensi.hdyn.ui.components.tripTitle
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing
import es.makensi.hdyn.ui.theme.modeIcon

/** Fewer trips than this and a time is an anecdote: said so, and drawn faint. */
private const val FEW = 3
/** "Half of them take …" needs a few to be halved. */
private const val RANGE_FROM = 5
private const val FIRST_TRIPS = 10

/** Where a line of the map leads: its route, or the trip itself. */
fun lineTarget(l: Explore.Line): Detail = l.routeKey?.split('>')?.let { (a, b) -> Detail.RouteD(a, b) } ?: Detail.TripD(l.trip.id)

/** What narrows the view down, each removable, and the way to the rest of the filters. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun FilterBar(state: ExploreState, places: Map<String, Place>) {
    val v = state.view
    val active = buildList<Pair<String, TripView>> {
        if (state.scope == Scope.ALL && v.place != null) {
            val here = placeName(places[v.place])
            val there = v.other?.let { placeName(places[it]) }
            add(
                when {
                    there == null -> if (v.direction == Direction.BOTH) here else stringResource(R.string.filter_dir_place, stringResource(directionLabel(v.direction)), here)
                    v.direction == Direction.LEAVING -> stringResource(R.string.route_from_to, here, there)
                    v.direction == Direction.ARRIVING -> stringResource(R.string.route_from_to, there, here)
                    else -> stringResource(R.string.filter_between, here, there)
                } to v.copy(place = null, other = null, direction = Direction.BOTH),
            )
        }
        if (state.scope == Scope.PLACE && v.direction != Direction.BOTH) add(stringResource(directionLabel(v.direction)) to v.copy(direction = Direction.BOTH))
        if (state.scope == Scope.PLACE && v.other != null) add(placeName(places[v.other]) to v.copy(other = null))
        if (v.modes.isNotEmpty()) add(v.modes.sorted().map { modeLabel(it) }.joinToString(", ") to v.copy(modes = emptySet()))
        if (v.days.isNotEmpty()) add(daysText(v.days) to v.copy(days = emptySet()))
        if (v.seasons.isNotEmpty()) add(v.seasons.sorted().map { stringResource(seasonLabel(it)) }.joinToString(", ") to v.copy(seasons = emptySet()))
        if (!v.anyTime) add(windowText(v.fromMinute, v.toMinute) to v.copy(fromMinute = 0, toMinute = TripView.DAY_MINUTES))
        periodText(v)?.let { add(it to v.copy(lastDays = null, fromDay = null, toDay = null)) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        AssistChip(
            onClick = { state.filtering = true }, label = { Text(stringResource(R.string.filters)) },
            leadingIcon = { Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp)) },
        )
        active.forEach { (label, without) ->
            val remove = stringResource(R.string.filter_remove, label)
            InputChip(
                selected = true, onClick = { state.set(without) }, label = { Text(label) },
                trailingIcon = { Icon(Icons.Outlined.Close, remove, Modifier.size(18.dp)) },
            )
        }
    }
}

/** "Group by" and "show": the two questions a chart answers, always visible. */
@Composable
private fun Pickers(state: ExploreState) {
    val v = state.view
    val groups = GroupBy.entries.filter { state.scope != Scope.ROUTE || it != GroupBy.ROUTE }
    Column {
        Picker(stringResource(R.string.pick_group), groups, v.groupBy, { stringResource(groupByLabel(it)) }) { state.set(v.copy(groupBy = it)) }
        Picker(stringResource(R.string.pick_measure), Measure.entries, v.measure, { stringResource(measureLabel(it)) }) { state.set(v.copy(measure = it)) }
    }
}

@Composable
fun <T> Picker(title: String, options: List<T>, selected: T, name: @Composable (T) -> String, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Spacing.touch).clickable(onClickLabel = title) { open = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The value takes what it needs, up to half the screen; the label wraps in the rest.
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(end = Spacing.m))
            Text(name(selected), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = (LocalConfiguration.current.screenWidthDp / 2).dp))
            Icon(Icons.Outlined.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Under its value, at the right; a long list opens at what is chosen, with some before it.
        val rowPx = with(LocalDensity.current) { Spacing.touch.roundToPx() }
        val scroll = remember(open) { ScrollState(((options.indexOf(selected) - 2) * rowPx).coerceAtLeast(0)) }
        Box(Modifier.align(Alignment.BottomEnd)) { DropdownMenu(expanded = open, onDismissRequest = { open = false }, scrollState = scroll) {
            options.forEach { o -> DropdownMenuItem(text = { Text(name(o)) }, onClick = { open = false; onPick(o) }) }
        } }
    }
}

/** The chart: one bar a group, from zero, its number beside it. A tap looks closer. */
@Composable
fun ChartCard(state: ExploreState, data: ExploreData, places: Map<String, Place>, nav: Nav) {
    val v = data.view
    val e = data.explored
    HCard {
        Pickers(state)
        if (e.groups.isEmpty()) {
            Text(stringResource(if (v == v.cleared()) R.string.explore_none else R.string.explore_none_filtered), style = MaterialTheme.typography.bodyMedium)
            if (v != v.cleared()) TextButton(onClick = { state.set(v.cleared()) }) { Text(stringResource(R.string.filters_clear)) }
            return@HCard
        }
        val all = e.all
        Column {
            Text(
                pluralStringResource(R.plurals.explore_total, all.trips.size, "%,d".format(locale(), all.trips.size), duration(all.trips.sumOf { it.durationS.toLong() })),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val s = all.stats
            if (v.measure.perTrip && e.routes == 1 && s != null && s.n >= RANGE_FROM) {
                Text(stringResource(R.string.explore_typical, duration(s.medianS), duration(s.p25S), duration(s.p75S)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (v.measure == Measure.MARGIN) Text(stringResource(R.string.explore_margin), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Times of different routes in one bar say which route was travelled, not which day is slower.
            if (v.measure.perTrip && v.groupBy != GroupBy.ROUTE && e.routes > 1) {
                Text(stringResource(R.string.explore_mixed, e.routes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary)
            }
        }
        val max = (e.groups + e.groups.flatMap { it.parts }).maxOf { it.value ?: 0 }.coerceAtLeast(1)
        Column {
            e.groups.forEach { g ->
                val target: (() -> Unit)? = if (v.groupBy == GroupBy.ROUTE) {
                    g.key.split('>').takeIf { ends -> ends.all { it in places } }?.let { (a, b) -> { nav.open(Detail.RouteD(a, b)) } }
                } else Explore.narrow(v, g.key)?.takeIf { it != v && e.groups.size > 1 }?.let { n -> { state.narrow(n.copy(groupBy = nextGroup(n, state.scope, e.routes))) } }
                GroupRow(g, v, max, groupLabel(v.groupBy, g.key, places), if (v.groupBy == GroupBy.MODE) Hdyn.modes.of(Mode.valueOf(g.key)) else MaterialTheme.colorScheme.primary, target)
            }
        }
    }
}

/** What is worth asking once the last question has been narrowed to one answer. */
private fun nextGroup(v: TripView, scope: Scope, routes: Int): GroupBy = buildList {
    if (scope != Scope.ROUTE && routes > 1) add(GroupBy.ROUTE)
    if (v.days.size != 1) add(GroupBy.WEEKDAY)
    if (v.anyTime) add(GroupBy.HOUR)
    if (v.modes.size != 1) add(GroupBy.MODE)
    add(GroupBy.MONTH)
}.first()

@Composable
private fun GroupRow(g: TripGroup, v: TripView, max: Int, label: String, color: Color, onClick: (() -> Unit)?) {
    val basis = g.basis(v.measure)
    val few = v.measure.perTrip && basis < FEW
    val s = g.stats
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touch).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(g.value?.let { measured(v.measure, it) } ?: stringResource(R.string.explore_untimed), style = MaterialTheme.typography.bodyLarge.merge(Numeric))
            }
            Bar(g.value ?: 0, max, if (few) color.copy(alpha = 0.4f) else color, Spacing.s)
            if (v.measure != Measure.COUNT) Text(
                when {
                    v.measure == Measure.TYPICAL && s != null && s.n >= RANGE_FROM && s.p75S - s.p25S >= 60 ->
                        pluralStringResource(R.plurals.explore_trips_range, basis, basis, duration(s.p25S), duration(s.p75S))
                    few && basis > 0 -> pluralStringResource(R.plurals.explore_only, basis, basis)
                    else -> pluralStringResource(R.plurals.route_trips, if (basis > 0) basis else g.trips.size, if (basis > 0) basis else g.trips.size)
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            g.parts.forEach { p ->
                val m = Mode.valueOf(p.key)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Icon(modeIcon(m), modeName(m), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box(Modifier.weight(1f)) { Bar(p.value ?: 0, max, Hdyn.modes.of(m).let { if (v.measure.perTrip && p.basis(v.measure) < FEW) it.copy(alpha = 0.4f) else it }, Spacing.xs) }
                    Text(
                        (p.value?.let { measured(v.measure, it) } ?: stringResource(R.string.explore_untimed)) + if (v.measure == Measure.COUNT) "" else " (${p.basis(v.measure)})",
                        style = MaterialTheme.typography.bodySmall.merge(Numeric), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (onClick != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Bar(value: Int, max: Int, color: Color, thickness: Dp) {
    Box(Modifier.fillMaxWidth().height(thickness)) {
        Box(Modifier.fillMaxWidth((value.toFloat() / max).coerceIn(0.005f, 1f)).fillMaxHeight().background(color, RoundedCornerShape(topEnd = Spacing.xs, bottomEnd = Spacing.xs)))
    }
}

/** The trips behind the chart, newest first. */
fun LazyListScope.exploreTrips(state: ExploreState, data: ExploreData, places: Map<String, Place>, nav: Nav) {
    val trips = data.explored.trips
    if (trips.isEmpty()) return
    item(key = "trips-title") { SectionTitle(pluralStringResource(R.plurals.route_trips, trips.size, trips.size)) }
    items(if (state.allTrips) trips else trips.take(FIRST_TRIPS), key = { it.id }) { t ->
        val route = state.scope == Scope.ROUTE
        TripRow(t, places, title = if (route) tripDay(t.start) else tripTitle(t, places), withDay = !route) { nav.open(Detail.TripD(t.id)) }
    }
    if (!state.allTrips && trips.size > FIRST_TRIPS) item(key = "trips-all") {
        TextButton(onClick = { state.allTrips = true }) { Text(stringResource(R.string.explore_all_trips, trips.size)) }
    }
}
