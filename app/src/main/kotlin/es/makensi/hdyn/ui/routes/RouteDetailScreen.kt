package es.makensi.hdyn.ui.routes

import es.makensi.hdyn.ui.components.BarTitle
import es.makensi.hdyn.ui.explore.WithFilters
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Comparison
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Trials
import es.makensi.hdyn.core.analysis.Yearly
import es.makensi.hdyn.core.analysis.Direction
import es.makensi.hdyn.core.analysis.GroupBy
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.ui.explore.ChartCard
import es.makensi.hdyn.ui.explore.FilterBar
import es.makensi.hdyn.ui.explore.Scope
import es.makensi.hdyn.ui.explore.exploreData
import es.makensi.hdyn.ui.explore.exploreTrips
import es.makensi.hdyn.ui.explore.rememberExploreState
import es.makensi.hdyn.ui.map.TripsMapCard
import es.makensi.hdyn.ui.map.drawnPlaces
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InsightCard
import es.makensi.hdyn.ui.components.hours
import es.makensi.hdyn.ui.components.ModeBadge
import es.makensi.hdyn.ui.components.deltaText
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.variantName
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RouteDetailScreen(fromId: String, toId: String, nav: Nav) {
    val c = LocalContext.current.container
    val analysis by c.analysis.collectAsState()
    val state = rememberExploreState(Scope.ROUTE, TripView(place = fromId, other = toId, direction = Direction.LEAVING, groupBy = GroupBy.WEEKDAY))
    val data by exploreData(state.view, analysis)
    val route = remember(analysis.knowledge, state.view) { c.route(fromId, toId, state.view) }
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    var renaming by remember { mutableStateOf<Variant?>(null) }
    val settings by c.settings.flow.collectAsState()
    val full = remember(analysis) { analysis.routes.firstOrNull { it.from.id == fromId && it.to.id == toId } }
    val trial = full?.let { trialToShow(analysis.knowledge.trials, it) }
    val trying = trial != null && trial.endedAt == null
    val cost = remember(full) { full?.let { Yearly.cost(it, System.currentTimeMillis()) } }
    val leave = remember(full, settings.arriveBy) { full?.let(c::leaveOn) }

    WithFilters(state, data?.explored?.trips?.size, analysis.knowledge.places) {
        BackHandler(enabled = state.views.size > 1) { state.undo() }

        Column(Modifier.fillMaxWidth()) {
            TopAppBar(
                            modifier = Modifier.padding(horizontal = Spacing.xs),
                title = {
                BarTitle(
                        when {
                            route == null -> ""
                            fromId == toId -> stringResource(R.string.trip_loop_from, placeName(route.from))
                            else -> stringResource(R.string.route_from_to, placeName(route.from), placeName(route.to))
                        },
                    )
                },
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
            if (route == null) return@Column
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                cost?.let { y ->
                    item {
                        Text(
                            if (y.waitingS >= 3600) stringResource(R.string.route_year_wait, hours(y.movingS), hours(y.waitingS)) else stringResource(R.string.route_year, hours(y.movingS)),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                // Of all its trips, whatever the filter shows.
                full?.let { r ->
                    leave?.let { l -> item(key = "leave") { LeaveCard(l, tomorrow = false, onClick = null) } }
                    trial?.let { t -> item(key = "trial") { TrialCard(t, r, onClick = null) } }
                }
                item(key = "filters") { FilterBar(state, places) }
                data?.let { d ->
                    item(key = "map") {
                        TripsMapCard(d.view, d.drawn, drawnPlaces(listOf(route.from, route.to).distinct()).map { it.copy(strong = true) }, onPlace = { nav.open(Detail.PlaceD(it)) }, onLine = {
                            // Its own route is this screen: the line stands for its latest trip.
                            nav.open(Detail.TripD(it.trip.id))
                        })
                    }
                    item(key = "chart") { ChartCard(state, d, places, nav) }
                }
                if (route.variants.isNotEmpty()) item {
                    Verdict(route.variants, route.comparisons) {
                        // A way travelled too few times to judge, next to one well known.
                        val few = full?.variants?.filter { it.timed.size < Trials.TARGET }?.maxByOrNull { it.timed.size }
                        if (few != null && full.variants.any { it.timed.size >= Trials.TARGET }) TryButton(full, trying, few.mode, variantKey = few.key, name = variantName(few))
                    }
                }
                val axisMax = route.variants.mapNotNull { it.stats?.maxS }.maxOrNull() ?: 0
                val axisMin = route.variants.mapNotNull { it.stats?.minS }.minOrNull() ?: 0
                items(route.variants, key = { it.key }) { v -> VariantCard(v, axisMin, axisMax) { renaming = v } }
                items(analysis.insights.filter { it.where == Insight.Where.ROUTE && routeKeyOf(it) == route.key }, key = { it.id }) { InsightCard(it, nav) }
                item { MapCompareCard(route, analysis.map[route.key], trying) }
                item { TransitCompareCard(route, analysis.transit[route.key], trying) }
                data?.let { exploreTrips(state, it, places, nav) }
                item { Spacer(Modifier.height(Spacing.xl)) }
            }
        }
        renaming?.let { v -> RenameDialog(v, onDismiss = { renaming = null }) }
    }
}

@Composable
private fun Verdict(variants: List<Variant>, comparisons: List<Comparison>, action: @Composable () -> Unit) {
    HCard {
        val clear = comparisons.firstOrNull { it.consistent }
        val text = when {
            clear != null -> stringResource(
                if (clear.matched) R.string.verdict_clear_matched else R.string.verdict_clear,
                variantName(clear.faster), deltaText(clear.medianDeltaS), (clear.probability * 10).toInt().coerceIn(1, 10),
            )
            variants.size < 2 -> stringResource(R.string.verdict_one_way)
            comparisons.isNotEmpty() -> stringResource(R.string.verdict_unclear)
            else -> {
                val worst = variants.minByOrNull { it.timed.size }!!
                stringResource(R.string.verdict_need_data, variantName(worst), worst.timed.size, Routes.MIN_TRIPS)
            }
        }
        Text(text, style = MaterialTheme.typography.bodyLarge)
        comparisons.filter { it !== clear }.forEach { cmp ->
            Text(
                stringResource(R.string.verdict_pair, variantName(cmp.faster), variantName(cmp.slower), deltaText(cmp.medianDeltaS), (cmp.probability * 10).toInt().coerceIn(0, 10)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        action()
    }
}

private fun routeKeyOf(i: Insight): String? = when (i) {
    is Insight.SlowDay -> i.route.key
    is Insight.Trend -> i.route.key
    else -> null
}

@Composable
private fun VariantCard(v: Variant, axisMin: Int, axisMax: Int, onRename: () -> Unit) {
    val color = Hdyn.modes.of(v.mode)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    HCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            ModeBadge(v.mode)
            Column(Modifier.weight(1f)) {
                Text(variantName(v), style = MaterialTheme.typography.titleMedium)
                Text(
                    pluralStringResource(R.plurals.route_trips, v.trips.size, v.trips.size) + " · " + distance(v.medianDistanceM),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onRename) { Icon(Icons.Outlined.Edit, stringResource(R.string.variant_rename)) }
        }
        val s = v.stats
        if (s == null) {
            Text(stringResource(R.string.variant_no_timing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(duration(s.medianS), style = Numeric.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize))
                // One trip, or all alike: "30 min–30 min" says nothing.
                val from = duration(s.p25S)
                val to = duration(s.p75S)
                if (from != to) Text(
                    stringResource(R.string.variant_range, from, to),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
            // Box on the route's shared time axis: whisker min–max, box p25–p75, tick at the median.
            val span = (axisMax - axisMin).coerceAtLeast(60).toFloat()
            Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                fun x(sec: Int) = size.width * (sec - axisMin) / span
                val mid = size.height / 2
                drawRoundRect(track, topLeft = Offset(0f, mid - 1.dp.toPx()), size = Size(size.width, 2.dp.toPx()))
                drawLine(color.copy(alpha = 0.6f), Offset(x(s.minS), mid), Offset(x(s.maxS), mid), strokeWidth = 2.dp.toPx())
                drawRoundRect(
                    color.copy(alpha = 0.45f), topLeft = Offset(x(s.p25S), 2.dp.toPx()),
                    size = Size((x(s.p75S) - x(s.p25S)).coerceAtLeast(3f), size.height - 4.dp.toPx()), cornerRadius = CornerRadius(4.dp.toPx()),
                )
                drawLine(color, Offset(x(s.medianS), 0f), Offset(x(s.medianS), size.height), strokeWidth = 3.dp.toPx())
            }
            if (v.timed.size < v.trips.size) {
                Text(
                    pluralStringResource(R.plurals.variant_untimed, v.trips.size - v.timed.size, v.trips.size - v.timed.size),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RenameDialog(v: Variant, onDismiss: () -> Unit) {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(v.name ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.variant_rename)) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text(stringResource(R.string.variant_name_hint)) })
        },
        confirmButton = { TextButton(onClick = { c.edit("variant name") { nameVariant(v.key, name) }; onDismiss() }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
