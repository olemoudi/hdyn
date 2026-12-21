package es.makensi.hdyn.ui.trip

import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Reason
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.ui.components.ConfirmDialog
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.ModeBadge
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.SwitchRow
import es.makensi.hdyn.ui.components.clock
import es.makensi.hdyn.ui.components.dayLabel
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.modeName
import es.makensi.hdyn.ui.components.tripTitle
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.ModeColors
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TripDetailScreen(id: String, onBack: () -> Unit) {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    val analysis by c.analysis.collectAsState()
    val trip = analysis.knowledge.trips.firstOrNull { it.id == id }
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    var confirmDelete by remember { mutableStateOf(false) }
    val settings by c.settings.flow.collectAsState()
    var askMap by remember { mutableStateOf(false) }
    var askStart by remember { mutableStateOf(false) }
    if (askStart && trip != null) StartPicker(trip, onDismiss = { askStart = false }) { newStart ->
        askStart = false
        c.edit("trip start set by user") { knowledge.update { es.makensi.hdyn.core.model.KnowledgeOps.setStart(it, trip.id, newStart) } }
    }
    if (askMap) {
        // The same opt-in as the place picker's map, said for trips: OSM sees the areas a trip went through.
        AlertDialog(
            onDismissRequest = { askMap = false },
            title = { Text(stringResource(R.string.map_consent_title)) },
            text = { Text(stringResource(R.string.map_consent_body)) },
            confirmButton = {
                TextButton(onClick = { askMap = false; c.edit("map tiles on (trip)") { this.settings.update { s -> s.copy(mapTiles = true) } } }) {
                    Text(stringResource(R.string.map_consent_yes))
                }
            },
            dismissButton = { TextButton(onClick = { askMap = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    Column(Modifier.fillMaxWidth()) {
        TopAppBar(
            title = { Text(if (trip != null) tripTitle(trip, places) else "") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back)) } },
            actions = { if (trip != null) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.trip_delete)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        if (trip == null) return@Column
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            item {
                HCard {
                    Text(dayLabel(trip.start), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                        ModeBadge(trip.effectiveMode, size = 44)
                        Column(Modifier.weight(1f)) {
                            Text(duration(trip.durationS), style = Numeric.copy(fontSize = MaterialTheme.typography.headlineSmall.fontSize))
                            Text(
                                stringResource(R.string.trip_row_sub, clock(trip.start), clock(trip.end), distance(trip.distanceM)),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    // How sure the departure is, and a way to say it when HDYN could not.
                    val doubtful = trip.startUncertaintyS > es.makensi.hdyn.core.analysis.Routes.MAX_START_DOUBT_S
                    when {
                        trip.startByUser -> Text(stringResource(R.string.trip_start_by_user), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        doubtful -> Text(stringResource(R.string.trip_start_doubt, duration(trip.startUncertaintyS)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        trip.startEstimated -> Text(stringResource(R.string.trip_start_estimated, duration(trip.startUncertaintyS)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (doubtful || trip.startEstimated || trip.startByUser) {
                        TextButton(onClick = { askStart = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text(stringResource(if (doubtful) R.string.trip_start_ask else R.string.trip_start_fix))
                        }
                    }
                    if (trip.stopsS > 0) {
                        Text(stringResource(R.string.trip_stops, duration(trip.stopsS)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                // On the map once map tiles are on (pan, pinch, full screen); the map-less drawing otherwise.
                val hasTrack = trip.track.isNotEmpty()
                if (settings.mapTiles && hasTrack) {
                    TrackMapCard(trip, Hdyn.modes)
                } else {
                    HCard {
                        TrackCanvas(trip, Hdyn.modes)
                        if (hasTrack) TextButton(onClick = { askMap = true }) { Text(stringResource(R.string.trip_show_on_map)) }
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.trip_legs)) }
            item { HCard { trip.legs.forEach { LegRow(it) } } }
            if (trip.reasons.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.trip_why)) }
                item {
                    HCard {
                        trip.reasons.forEach { r -> Text("• " + reasonText(r, trip), style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            item { SectionTitle(stringResource(R.string.trip_correct)) }
            item {
                HCard {
                    Text(stringResource(R.string.trip_correct_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        listOf(Mode.WALK, Mode.BIKE, Mode.CAR, Mode.TRANSIT).forEach { m ->
                            FilterChip(
                                selected = trip.effectiveMode == m,
                                onClick = { scope.launch { c.setTripMode(trip.id, if (trip.modeByUser == m) null else m) } },
                                label = { Text(modeName(m)) },
                                leadingIcon = { Icon(es.makensi.hdyn.ui.theme.modeIcon(m), null, Modifier.size(18.dp)) },
                            )
                        }
                    }
                    if (trip.modeByUser != null) {
                        Text(stringResource(R.string.trip_mode_by_you), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    SwitchRow(
                        stringResource(R.string.trip_exclude), stringResource(R.string.trip_exclude_sub), trip.excluded,
                    ) { v -> scope.launch { c.setTripExcluded(trip.id, v) } }
                }
            }
            item { Spacer(Modifier.height(Spacing.xl)) }
        }
    }
    if (confirmDelete && trip != null) {
        ConfirmDialog(
            stringResource(R.string.trip_delete), stringResource(R.string.trip_delete_body), stringResource(R.string.delete),
            onConfirm = { c.edit("trip deleted") { deleteTrip(trip.id) }; onBack() }, onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun LegRow(l: Leg) {
    Row(Modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(Hdyn.modes.of(l.mode)))
        Spacer(Modifier.width(Spacing.m))
        Text(modeName(l.mode), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (l.distanceM > 0) Text(distance(l.distanceM) + "  ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(duration(l.durationS), style = Numeric)
    }
}

@Composable
private fun reasonText(r: Reason, t: Trip): String {
    val waitBefore = t.legs.zipWithNext().firstOrNull { (a, b) -> a.mode == Mode.WAIT && b.mode != Mode.WALK && b.mode != Mode.WAIT }?.first?.durationS ?: 0
    val walkBefore = t.legs.takeWhile { it.mode == Mode.WALK || it.mode == Mode.WAIT }.filter { it.mode == Mode.WALK }.sumOf { it.durationS }
    return when (r) {
        Reason.WALK_SPEED -> stringResource(R.string.reason_walk_speed)
        Reason.BIKE_SPEED -> stringResource(R.string.reason_bike_speed)
        Reason.ACTIVITY_VEHICLE -> stringResource(R.string.reason_activity_vehicle)
        Reason.ACTIVITY_BIKE -> stringResource(R.string.reason_activity_bike)
        Reason.WAITED_BEFORE_VEHICLE -> stringResource(R.string.reason_waited, duration(waitBefore))
        Reason.UNDERGROUND_GAPS -> stringResource(R.string.reason_underground)
        Reason.TRANSFER -> stringResource(R.string.reason_transfer)
        Reason.LONG_WALK_TO_VEHICLE -> stringResource(R.string.reason_long_walk, duration(walkBefore))
        Reason.VEHICLE_FROM_DOOR -> stringResource(R.string.reason_from_door)
        Reason.STOPS_AT_TRANSIT -> stringResource(R.string.reason_stops_at)
        Reason.STOPS_OFF_TRANSIT -> stringResource(R.string.reason_stops_off)
        Reason.LEARNED_FROM_ROUTE -> stringResource(R.string.reason_learned)
    }
}

/**
 * The track without a map: an aspect-correct local projection fitted to the box, each piece
 * coloured by the leg it belongs to, the start hollow and the end filled.
 */
@Composable
private fun TrackCanvas(trip: Trip, modes: ModeColors) {
    val pts = remember(trip.track) { TrackCodec.decode(trip.track) }
    val bg = MaterialTheme.colorScheme.surfaceContainerHighest
    val onSurface = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(es.makensi.hdyn.ui.theme.Spacing.trackHeight)) {
        if (pts.size < 2) return@Canvas
        val lat0 = pts.first().lat; val lon0 = pts.first().lon
        val xy = pts.map { Geo.toXY(it.lat, it.lon, lat0, lon0) }
        val minX = xy.minOf { it.first }; val maxX = xy.maxOf { it.first }
        val minY = xy.minOf { it.second }; val maxY = xy.maxOf { it.second }
        val pad = 16.dp.toPx()
        val scale = minOf((size.width - 2 * pad) / (maxX - minX).coerceAtLeast(1.0), (size.height - 2 * pad) / (maxY - minY).coerceAtLeast(1.0)).toFloat()
        val offX = (size.width - (maxX - minX).toFloat() * scale) / 2
        val offY = (size.height - (maxY - minY).toFloat() * scale) / 2
        fun p(i: Int) = Offset(offX + ((xy[i].first - minX) * scale).toFloat(), size.height - offY - ((xy[i].second - minY) * scale).toFloat())
        for (i in 1 until pts.size) {
            val mid = (pts[i - 1].tS + pts[i].tS) / 2
            val leg = trip.legs.firstOrNull { mid in it.fromS..it.toS } ?: trip.legs.lastOrNull()
            val color = modes.of(leg?.mode ?: trip.effectiveMode)
            drawLine(color, p(i - 1), p(i), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        }
        drawCircle(bg, radius = 7.dp.toPx(), center = p(0))
        drawCircle(onSurface, radius = 7.dp.toPx(), center = p(0), style = Stroke(2.5.dp.toPx()))
        drawCircle(onSurface, radius = 7.dp.toPx(), center = p(pts.size - 1))
    }
}

/** "When did you leave?": a time on the trip's day, before it arrived. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun StartPicker(trip: Trip, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    val ctx = LocalContext.current
    val zone = java.time.ZoneId.systemDefault()
    val at = java.time.Instant.ofEpochMilli(trip.start).atZone(zone)
    val state = androidx.compose.material3.rememberTimePickerState(at.hour, at.minute, android.text.format.DateFormat.is24HourFormat(ctx))
    // The day of the arrival; a time after the arrival's means the day before (a trip across midnight).
    val endAt = java.time.Instant.ofEpochMilli(trip.end).atZone(zone)
    var picked = endAt.withHour(state.hour).withMinute(state.minute).withSecond(0).withNano(0)
    if (!picked.isBefore(endAt)) picked = picked.minusDays(1)
    val ms = picked.toInstant().toEpochMilli()
    val valid = ms < trip.end - 60_000 && trip.end - ms <= 6 * 3_600_000L
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.trip_start_pick_title)) },
        text = {
            Column {
                androidx.compose.material3.TimeInput(state)
                Text(
                    stringResource(R.string.trip_start_pick_help, clock(trip.end)),
                    style = MaterialTheme.typography.bodySmall, color = if (valid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPick(ms) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

