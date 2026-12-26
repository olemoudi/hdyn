package es.makensi.hdyn.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Summary
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.tracking.BatteryLedger
import es.makensi.hdyn.core.battery.BatteryCost
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.InsightText
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.batteryPct
import es.makensi.hdyn.ui.components.TripRow
import es.makensi.hdyn.ui.components.clock
import es.makensi.hdyn.ui.components.clockOfMinute
import es.makensi.hdyn.ui.components.deltaText
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.modeName
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.variantName
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.format.TextStyle
import java.util.Locale

@Composable
fun HomeScreen(nav: Nav) {
    val c = LocalContext.current.container
    val analysis by c.analysis.collectAsState()
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    val recent = remember(analysis.knowledge) { analysis.knowledge.trips.sortedByDescending { it.start }.take(8) }

    LazyColumn(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        item {
            Text(
                stringResource(R.string.home_title), style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(top = Spacing.xl, bottom = Spacing.xs),
            )
            Text(stringResource(R.string.home_tagline), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item { SetupCard() }
        item { StatusCard() }
        item { es.makensi.hdyn.ui.steps.StepsCard { nav.open(Detail.Steps) } }
        if (analysis.insights.isNotEmpty()) {
            item { SectionTitle(stringResource(R.string.insights_title)) }
            items(analysis.insights.take(6), key = { it.id }) { InsightCard(it, nav) }
        }
        analysis.summary?.let { s -> if (s.thisWeek.trips > 0 || s.averageMovingS != null) item { SummaryCard(s) } }
        if (analysis.ready) item { SectionTitle(stringResource(R.string.recent_trips)) }
        if (recent.isEmpty()) {
            // Empty is an answer: not said before the trips have been read.
            if (analysis.ready) item {
                EmptyState(Icons.Outlined.DirectionsWalk, stringResource(R.string.empty_trips_title), stringResource(R.string.empty_trips_body))
            }
        } else {
            items(recent, key = { it.id }) { t -> TripRow(t, places) { nav.open(Detail.TripD(t.id)) } }
        }
        item { Spacer(Modifier.height(Spacing.xl)) }
    }
}

@Composable
private fun StatusCard() {
    val ctx = LocalContext.current
    val c = ctx.container
    val state by c.tracker.state.collectAsState()
    val settings by c.settings.flow.collectAsState()
    val analysis by c.analysis.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var today by mutableStateOfDay(c.ledger)
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis(); today = c.ledger.day()
            delay(30_000)
        }
    }
    HCard {
        val (title, sub) = when {
            settings.trackingPaused -> stringResource(R.string.status_paused) to stringResource(R.string.status_paused_sub)
            state.phase == Phase.MOVING -> {
                val start = state.trip?.start ?: now
                stringResource(R.string.status_moving, duration((now - start) / 1000)) to stringResource(R.string.status_moving_sub, clock(start))
            }
            state.phase == Phase.STAYING && state.stay != null -> {
                val stay = state.stay!!
                val place = Places.match(analysis.knowledge.places, stay.lat, stay.lon)
                val where = if (place != null) placeName(place) else stringResource(R.string.status_somewhere)
                stringResource(R.string.status_at, where) to
                    if (stay.provisional) stringResource(R.string.status_since_unknown) else stringResource(R.string.status_since, clock(stay.since))
            }
            else -> stringResource(R.string.status_waiting) to stringResource(R.string.status_waiting_sub)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            val dot = when {
                settings.trackingPaused -> MaterialTheme.colorScheme.outline
                state.phase == Phase.MOVING -> MaterialTheme.colorScheme.secondary
                else -> MaterialTheme.colorScheme.primary
            }
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val gpsMin = (today.gpsS / 60).toInt()
        val budget = settings.gpsBudgetMin
        LinearProgressIndicator(
            progress = { (gpsMin.toFloat() / budget).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
            color = if (gpsMin >= budget) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        Text(
            stringResource(R.string.status_battery, batteryPct(BatteryCost.estimatePct(today, c.ledger.capacityMah())), gpsMin, budget),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun mutableStateOfDay(l: BatteryLedger) = remember { androidx.compose.runtime.mutableStateOf(l.day()) }

@Composable
private fun InsightCard(i: Insight, nav: Nav) {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    val routeTarget: Detail? = when (i) {
        is Insight.FasterVariant -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.DepartureTime -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.SlowDay -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.Trend -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.AlreadyBest -> Detail.RouteD(i.route.from.id, i.route.to.id)
        is Insight.GoodTiming -> Detail.RouteD(i.d.route.from.id, i.d.route.to.id)
        is Insight.MapRoute -> Detail.RouteD(i.advice.route.from.id, i.advice.route.to.id)
        is Insight.TransitRoute -> Detail.RouteD(i.advice.route.from.id, i.advice.route.to.id)
        is Insight.SuggestPlace -> Detail.PlaceD(i.place.id)
        is Insight.SuggestSpot -> null
        is Insight.PlaceGuess -> null
    }
    HCard(onClick = routeTarget?.let { t -> { nav.open(t) } }) {
        Row(verticalAlignment = Alignment.Top) {
            // Good news gets its own mark: a well done is not advice.
            Icon(
                if (i.positive) Icons.Outlined.Celebration else Icons.Outlined.Lightbulb, contentDescription = null,
                tint = if (i.positive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 2.dp).size(20.dp),
            )
            Spacer(Modifier.size(Spacing.m))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                val (title, body) = insightText(i)
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { scope.launch { c.dismissInsight(i.id) } }) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.dismiss))
            }
        }
        // "Save it": the place's own dialog (name, kind, radius, map), one tap from here.
        if (i is Insight.SuggestPlace || i is Insight.SuggestSpot) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(onClick = {
                    when (i) {
                        is Insight.SuggestPlace -> c.sharedPoints.editPlace(i.place.id)
                        is Insight.SuggestSpot -> c.sharedPoints.newAt(i.spot.lat, i.spot.lon)
                        else -> Unit
                    }
                }) { Text(stringResource(R.string.suggest_save)) }
                TextButton(onClick = {
                    when (i) {
                        is Insight.SuggestPlace -> c.edit("suggested place ignored") { updatePlace(i.place.copy(ignored = true)) }
                        is Insight.SuggestSpot -> c.edit("suggested spot ignored") { ignoreSpot(i.spot.lat, i.spot.lon) }
                        else -> Unit
                    }
                }) { Text(stringResource(R.string.suggest_not_place)) }
            }
        }
        if (i is Insight.PlaceGuess) {
            val name = stringResource(if (i.kind == PlaceKind.HOME) R.string.kind_home else R.string.kind_work)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(onClick = {
                    c.edit("place guess confirmed") { saveAnchor(i.place.copy(kind = i.kind, name = name)); dismissInsight(i.id) }
                }) { Text(stringResource(R.string.guess_yes, stringResource(if (i.kind == PlaceKind.HOME) R.string.kind_home_lower else R.string.kind_work_lower))) }
                TextButton(onClick = { scope.launch { c.dismissInsight(i.id) } }) { Text(stringResource(R.string.guess_no)) }
            }
        }
    }
}

@Composable
private fun insightText(i: Insight): Pair<String, String> = InsightText.of(LocalContext.current, i)

private val MODE_ORDER = listOf(Mode.WALK, Mode.BIKE, Mode.TRANSIT, Mode.CAR, Mode.WAIT)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryCard(s: Summary) {
    val modes = Hdyn.modes
    val avg = s.averageMovingS
    HCard {
        Text(stringResource(R.string.summary_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.summary_moving, duration(s.thisWeek.movingS)), style = MaterialTheme.typography.titleLarge)
        Text(
            pluralStringResource(R.plurals.summary_trips, s.thisWeek.trips, s.thisWeek.trips) + " · " + distance(s.thisWeek.distanceM.toInt()),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (avg != null && avg > 0) {
            val pct = ((s.thisWeek.movingS - avg) * 100 / avg).toInt()
            Text(
                when {
                    pct > 0 -> stringResource(R.string.summary_vs_avg_more, pct, duration(avg))
                    pct < 0 -> stringResource(R.string.summary_vs_avg_less, -pct, duration(avg))
                    else -> stringResource(R.string.summary_vs_avg_same, duration(avg))
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // This week by mode: one stacked bar.
        val total = s.thisWeek.byMode.values.sum().coerceAtLeast(1)
        val track = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
            drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
            var x = 0f
            for (m in MODE_ORDER) {
                val v = s.thisWeek.byMode[m] ?: continue
                val w = size.width * v / total
                drawRect(modes.of(m), topLeft = Offset(x, 0f), size = Size(w, size.height))
                x += w
            }
        }
        // Wraps: mode names in Spanish are long ("transporte público 1 h 01 min").
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (m in MODE_ORDER) {
                val v = s.thisWeek.byMode[m] ?: continue
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(modes.of(m)))
                    Spacer(Modifier.size(Spacing.xs))
                    Text("${modeName(m)} ${duration(v)}", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        // The last weeks: is moving time going up or down?
        val weeks = s.previous + s.thisWeek
        val max = weeks.maxOf { it.movingS }.coerceAtLeast(1)
        val bar = MaterialTheme.colorScheme.primary
        val past = MaterialTheme.colorScheme.outlineVariant
        Text(stringResource(R.string.summary_weeks), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.s))
        Canvas(Modifier.fillMaxWidth().height(Spacing.chartHeight)) {
            val n = weeks.size
            val gap = 6.dp.toPx()
            val w = (size.width - gap * (n - 1)) / n
            weeks.forEachIndexed { i, wk ->
                val h = (size.height * wk.movingS / max).coerceAtLeast(2f)
                drawRoundRect(
                    if (i == n - 1) bar else past,
                    topLeft = Offset(i * (w + gap), size.height - h), size = Size(w, h), cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
        }
        Text(stringResource(R.string.summary_week_axis), style = Numeric.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
