package es.makensi.hdyn.ui.routes

import es.makensi.hdyn.ui.components.tripDay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import es.makensi.hdyn.core.analysis.TripFilter
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InsightCard
import es.makensi.hdyn.ui.components.hours
import es.makensi.hdyn.ui.components.ModeBadge
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.TripRow
import es.makensi.hdyn.ui.components.deltaText
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.variantName
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing

private enum class Days { ALL, WEEKDAYS, WEEKEND }
private enum class Window(val from: Int, val to: Int) { ALL(0, 1440), MORNING(300, 720), AFTERNOON(720, 1200), NIGHT(1200, 300) }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RouteDetailScreen(fromId: String, toId: String, nav: Nav) {
    val c = LocalContext.current.container
    val analysis by c.analysis.collectAsState()
    var days by rememberSaveable { mutableStateOf(Days.ALL) }
    var window by rememberSaveable { mutableStateOf(Window.ALL) }
    val filter = TripFilter(
        days = when (days) { Days.ALL -> TripFilter().days; Days.WEEKDAYS -> TripFilter.WEEKDAYS; Days.WEEKEND -> TripFilter.WEEKEND },
        fromMinute = window.from, toMinute = window.to,
    )
    val route = remember(analysis.knowledge, days, window) { c.route(fromId, toId, filter) }
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    var renaming by remember { mutableStateOf<Variant?>(null) }
    val settings by c.settings.flow.collectAsState()
    val full = remember(analysis) { analysis.routes.firstOrNull { it.from.id == fromId && it.to.id == toId } }
    val trial = full?.let { trialToShow(analysis.knowledge.trials, it) }
    val trying = trial != null && trial.endedAt == null
    val cost = remember(full) { full?.let { Yearly.cost(it, System.currentTimeMillis()) } }
    val leave = remember(full, settings.arriveBy) { full?.let(c::leaveOn) }

    Column(Modifier.fillMaxWidth()) {
        TopAppBar(
            title = { Text(if (route != null) stringResource(R.string.route_from_to, placeName(route.from), placeName(route.to)) else "") },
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
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Days.entries.forEach { d ->
                        FilterChip(selected = days == d, onClick = { days = d }, label = { Text(stringResource(daysLabel(d))) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Window.entries.forEach { w ->
                        FilterChip(selected = window == w, onClick = { window = w }, label = { Text(stringResource(windowLabel(w))) })
                    }
                }
            }
            item {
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
            item { SectionTitle(pluralStringResource(R.plurals.route_trips, route.trips.size, route.trips.size)) }
            items(route.trips.sortedByDescending { it.start }, key = { it.id }) { t -> TripRow(t, places, title = tripDay(t.start)) { nav.open(Detail.TripD(t.id)) } }
            item { Spacer(Modifier.height(Spacing.xl)) }
        }
    }
    renaming?.let { v -> RenameDialog(v, onDismiss = { renaming = null }) }
}

private fun daysLabel(d: Days) = when (d) {
    Days.ALL -> R.string.filter_all_days
    Days.WEEKDAYS -> R.string.filter_weekdays
    Days.WEEKEND -> R.string.filter_weekend
}

private fun windowLabel(w: Window) = when (w) {
    Window.ALL -> R.string.filter_all_day
    Window.MORNING -> R.string.filter_morning
    Window.AFTERNOON -> R.string.filter_afternoon
    Window.NIGHT -> R.string.filter_night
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
