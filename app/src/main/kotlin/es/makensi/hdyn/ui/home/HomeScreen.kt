package es.makensi.hdyn.ui.home

import java.util.Optional
import es.makensi.hdyn.ui.loaded
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.material.icons.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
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
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Leave
import es.makensi.hdyn.core.analysis.Summary
import es.makensi.hdyn.core.analysis.Trials
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InsightCard
import es.makensi.hdyn.ui.components.NavRow
import es.makensi.hdyn.ui.Tab
import es.makensi.hdyn.ui.routes.LeaveCard
import es.makensi.hdyn.ui.routes.TrialCard
import es.makensi.hdyn.ui.components.ScreenTitle
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.TripRow
import es.makensi.hdyn.ui.components.clock
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.modeName
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** The most telling ones; the rest are one tap away, so they do not bury the week. */
private const val FIRST_INSIGHTS = 3

@Composable
fun HomeScreen(nav: Nav) {
    val c = LocalContext.current.container
    val analysis by c.analysis.collectAsState()
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    var allInsights by rememberSaveable { mutableStateOf(false) }
    val recent = remember(analysis.knowledge) { analysis.knowledge.trips.sortedByDescending { it.start }.take(8) }

    val insights = analysis.insights.filter { it.where == Insight.Where.HOME }
    val trying = remember(analysis) { analysis.routes.mapNotNull { r -> Trials.active(analysis.knowledge, r)?.let { it to r } } }
    val settings by c.settings.flow.collectAsState()
    val tracking by c.tracker.state.collectAsState()
    var minute by remember { mutableLongStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); minute++ } }
    val leaving by loaded("leave", analysis, settings.arriveBy, tracking.phase, tracking.stay, minute) {
        if (analysis.ready) withContext(Dispatchers.Default) { Optional.ofNullable(c.nextLeave()) } else null
    }
    val leave = leaving?.orElse(null)

    val toName by loaded("unnamed", analysis, settings.dismissedInsights) { if (analysis.ready) withContext(Dispatchers.Default) { c.toName().size } else null }
    val unnamed = toName ?: 0

    LazyColumn(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        item {
            ScreenTitle(stringResource(R.string.home_title)) {
                IconButton(onClick = { nav.open(Detail.Settings) }) { Icon(Icons.Outlined.Settings, stringResource(R.string.tab_settings)) }
            }
        }
        item { SetupCard() }
        item { IssueCard(nav) }
        item { StatusCard() }
        leave?.let { l -> item(key = "leave") { LeaveCard(l, l.day != LocalDate.now()) { nav.open(Detail.RouteD(l.route.from.id, l.route.to.id)) } } }
        items(trying, key = { "trial" + it.first.id }) { (t, r) -> TrialCard(t, r) { nav.open(Detail.RouteD(r.from.id, r.to.id)) } }
        items(if (allInsights) insights else insights.take(FIRST_INSIGHTS), key = { it.id }) { InsightCard(it, nav) }
        if (insights.size > FIRST_INSIGHTS) item {
            TextButton(onClick = { allInsights = !allInsights }) {
                Text(if (allInsights) stringResource(R.string.insights_less) else stringResource(R.string.insights_all, insights.size))
            }
        }
        if (unnamed > 0) item(key = "unnamed") {
            NavRow(stringResource(R.string.name_title), pluralStringResource(R.plurals.name_count, unnamed, unnamed)) { nav.openTab(Tab.PLACES) }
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
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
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
    }
}

private val MODE_ORDER = listOf(Mode.WALK, Mode.RUN, Mode.BIKE, Mode.TRANSIT, Mode.CAR, Mode.WAIT)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryCard(s: Summary) {
    val modes = Hdyn.modes
    val avg = s.averageMovingS
    HCard {
        Text(stringResource(R.string.summary_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        Text(stringResource(R.string.summary_week_axis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
