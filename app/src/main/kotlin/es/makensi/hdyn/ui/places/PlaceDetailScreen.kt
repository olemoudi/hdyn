package es.makensi.hdyn.ui.places

import es.makensi.hdyn.ui.components.BarTitle
import es.makensi.hdyn.ui.explore.WithFilters
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.explore.ChartCard
import es.makensi.hdyn.ui.explore.FilterBar
import es.makensi.hdyn.ui.explore.Scope
import es.makensi.hdyn.ui.explore.exploreData
import es.makensi.hdyn.ui.explore.exploreTrips
import es.makensi.hdyn.ui.explore.lineTarget
import es.makensi.hdyn.ui.explore.rememberExploreState
import es.makensi.hdyn.ui.map.TripsMapCard
import es.makensi.hdyn.ui.map.drawnPlaces
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InfoRow
import es.makensi.hdyn.ui.components.clockOfMinute
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.shortDate
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.delay

/** One place: the trips that come and go, compared any way, and the time spent there. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceDetailScreen(id: String, nav: Nav) {
    val ctx = LocalContext.current
    val c = ctx.container
    val analysis by c.analysis.collectAsState()
    val place = analysis.knowledge.places.firstOrNull { it.id == id }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); now = System.currentTimeMillis() } }
    val stats = remember(analysis.knowledge, now) { c.placeStats(now)[id] }
    val is24 = android.text.format.DateFormat.is24HourFormat(ctx)

    val editor = remember { PlaceEditor() }
    PlaceEditorDialogs(editor, analysis.knowledge.places.filter { !it.ignored }, onGone = nav::back)

    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    val state = rememberExploreState(Scope.PLACE, TripView(place = id))
    val data by exploreData(state.view, analysis)
    WithFilters(state, data?.explored?.trips?.size, analysis.knowledge.places) {
        BackHandler(enabled = state.views.size > 1) { state.undo() }

        Column(Modifier.fillMaxWidth()) {
            TopAppBar(
                            modifier = Modifier.padding(horizontal = Spacing.xs),
                title = { BarTitle(place?.let { placeName(it) } ?: "") },
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back)) } },
                actions = { if (place?.anchor == true) IconButton(onClick = { editor.edit(place, isNew = false) }) { Icon(Icons.Outlined.Edit, stringResource(R.string.place_edit)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
            if (place == null) return@Column
            LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                if (!place.anchor) item(key = "name") { Button(onClick = { editor.edit(place, isNew = false) }) { Text(stringResource(R.string.name_action)) } }
                item(key = "filters") { FilterBar(state, places) }
                data?.let { d ->
                    item(key = "map") {
                        val ends = remember(d) { d.explored.trips.flatMap { listOf(it.fromPlace, it.toPlace) }.toSet() + id }
                        TripsMapCard(
                            d.view, d.drawn, drawnPlaces(places.values.filter { it.id in ends && (it.id == id || !it.ignored && Places.isKnown(it)) }, current = id),
                            onPlace = { if (it != id) nav.open(Detail.PlaceD(it)) }, onLine = { nav.open(lineTarget(it)) },
                        )
                    }
                    item(key = "chart") { ChartCard(state, d, places, nav) }
                }
                item(key = "week") { HCard {
                    Text(stringResource(R.string.pd_this_week), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(duration(stats?.thisWeekS ?: 0), style = MaterialTheme.typography.headlineSmall)
                    val avg = stats?.averageWeekS
                    Text(
                        if (avg != null) stringResource(R.string.pd_average, duration(avg)) else stringResource(R.string.pd_average_none),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (stats != null) {
                        val weeks = stats.weeksS
                        val max = weeks.max().coerceAtLeast(1)
                        val bar = MaterialTheme.colorScheme.primary
                        val past = MaterialTheme.colorScheme.outlineVariant
                        Canvas(Modifier.fillMaxWidth().padding(top = Spacing.s).height(Spacing.chartHeight)) {
                            val n = weeks.size
                            val gap = 6.dp.toPx()
                            val w = (size.width - gap * (n - 1)) / n
                            weeks.forEachIndexed { i, s ->
                                val h = (size.height * s / max).coerceAtLeast(2f)
                                drawRoundRect(if (i == n - 1) bar else past, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(4.dp.toPx()))
                            }
                        }
                        Text(stringResource(R.string.summary_week_axis), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } }
                item(key = "habits") { HCard {
                    stats?.arriveMinute?.let { InfoRow(stringResource(R.string.pd_arrive), clockOfMinute(it, is24)) }
                    stats?.leaveMinute?.let { InfoRow(stringResource(R.string.pd_leave), clockOfMinute(it, is24)) }
                    InfoRow(stringResource(R.string.pd_visits_4w), pluralStringResource(R.plurals.place_visits, stats?.visitsLast4Weeks ?: 0, stats?.visitsLast4Weeks ?: 0))
                    InfoRow(stringResource(R.string.pd_time_4w), duration(stats?.last4WeeksS ?: 0))
                    InfoRow(stringResource(R.string.pd_visits_total), pluralStringResource(R.plurals.place_visits, place.visits, place.visits))
                    if (place.firstSeen > 0) InfoRow(stringResource(R.string.pd_first_seen), shortDate(place.firstSeen))
                } }
                data?.let { exploreTrips(state, it, places, nav) }
                item { Spacer(Modifier.height(Spacing.xl)) }
            }
        }
    }
}
