package es.makensi.hdyn.ui.places

import android.annotation.SuppressLint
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.ui.components.ConfirmDialog
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private fun kindIcon(p: Place): ImageVector = when {
    p.anchor && p.kind == PlaceKind.HOME -> Icons.Outlined.Home
    p.anchor && p.kind == PlaceKind.WORK -> Icons.Outlined.Work
    else -> Icons.Outlined.Place
}

/** Edit target: an existing place or a new anchor at a position. */
private data class Editing(val place: Place, val isNew: Boolean)

@Composable
fun PlacesScreen() {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val analysis by c.analysis.collectAsState()
    val places = analysis.knowledge.places.filter { !it.ignored }
    val anchors = places.filter { it.anchor }
    val frequent = places.filter { !it.anchor && Places.isKnown(it) }.sortedByDescending { it.visits }
    val occasional = places.filter { !it.anchor && !Places.isKnown(it) }.sortedByDescending { it.lastSeen }
    var showOccasional by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var locating by remember { mutableStateOf(false) }
    var locateFailed by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            item {
                Text(stringResource(R.string.tab_places), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = Spacing.xl))
                Text(stringResource(R.string.places_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item { SectionTitle(stringResource(R.string.places_anchors)) }
            if (anchors.isEmpty()) item { Text(stringResource(R.string.places_no_anchors), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(anchors, key = { it.id }) { p -> PlaceRow(p, places) { editing = Editing(p, false) } }
            item { SectionTitle(stringResource(R.string.places_learnt)) }
            if (frequent.isEmpty()) {
                item { EmptyState(Icons.Outlined.Place, stringResource(R.string.places_empty_title), stringResource(R.string.places_empty_body)) }
            }
            items(frequent, key = { it.id }) { p -> PlaceRow(p, places) { editing = Editing(p, false) } }
            if (occasional.isNotEmpty()) {
                item {
                    TextButton(onClick = { showOccasional = !showOccasional }) {
                        Text(pluralStringResource(if (showOccasional) R.plurals.places_hide_occasional else R.plurals.places_show_occasional, occasional.size, occasional.size))
                    }
                }
                if (showOccasional) items(occasional, key = { it.id }) { p -> PlaceRow(p, places) { editing = Editing(p, false) } }
            }
            item { Spacer(Modifier.height(96.dp)) }
        }
        ExtendedFloatingActionButton(
            onClick = {
                if (!Permissions.fine(ctx)) { locateFailed = true; return@ExtendedFloatingActionButton }
                locating = true
                scope.launch {
                    val loc = currentLocation(ctx)
                    locating = false
                    if (loc == null) locateFailed = true
                    else editing = Editing(Place(id = c.newPlaceId(), lat = loc.first, lon = loc.second, radiusM = 150, anchor = true), isNew = true)
                }
            },
            icon = { Icon(Icons.Outlined.Add, null) },
            text = { Text(stringResource(if (locating) R.string.places_locating else R.string.places_add_here)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(Spacing.l),
        )
    }
    editing?.let { e -> PlaceDialog(e.place, e.isNew, onDismiss = { editing = null }) }
    if (locateFailed) {
        AlertDialog(
            onDismissRequest = { locateFailed = false },
            text = { Text(stringResource(R.string.places_locate_failed)) },
            confirmButton = { TextButton(onClick = { locateFailed = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun PlaceRow(p: Place, all: List<Place>, onClick: () -> Unit) {
    val guess = remember(p, all) { Places.guessKind(p, all) }
    HCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Icon(kindIcon(p), null, tint = if (p.anchor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(placeName(p), style = MaterialTheme.typography.titleMedium)
                Text(
                    pluralStringResource(R.plurals.place_visits, p.visits, p.visits) + (habit(p)?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (guess != null) {
                    Text(
                        stringResource(R.string.place_looks_like, stringResource(if (guess == PlaceKind.HOME) R.string.kind_home_lower else R.string.kind_work_lower)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary,
                    )
                }
            }
        }
    }
}

/** "Mostly weekday mornings", from the hour-of-week histogram. */
@Composable
private fun habit(p: Place): String? {
    val h = p.hourOfWeek
    if (h.size < 168 || h.sum() < 60) return null
    val weekday = (0 until 5 * 24).sumOf { h[it] }
    val weekend = (5 * 24 until 168).sumOf { h[it] }
    val days = if (weekday >= weekend * 2.5) 0..4 else if (weekend > weekday) 5..6 else 0..6
    val byPart = IntArray(4)
    for (d in days) for (hr in 0 until 24) byPart[hr / 6] += h[d * 24 + hr]
    val part = byPart.indices.maxBy { byPart[it] }
    val daysText = stringResource(
        when (days) { 0..4 -> R.string.habit_weekdays; 5..6 -> R.string.habit_weekends; else -> R.string.habit_any_day },
    )
    val partText = stringResource(
        when (part) { 0 -> R.string.habit_night; 1 -> R.string.habit_morning; 2 -> R.string.habit_afternoon; else -> R.string.habit_evening },
    )
    return stringResource(R.string.habit_line, daysText, partText)
}

@Composable
private fun PlaceDialog(p: Place, isNew: Boolean, onDismiss: () -> Unit) {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(p.name ?: "") }
    var kind by remember { mutableStateOf(p.kind) }
    var radius by remember { mutableFloatStateOf(p.radiusM.toFloat().coerceIn(80f, 400f)) }
    var confirmRemove by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isNew) R.string.place_new else if (p.anchor) R.string.place_edit else R.string.place_learnt_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (!p.anchor && !isNew) {
                    Text(stringResource(R.string.place_learnt_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text(stringResource(R.string.place_name)) })
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    FilterChip(selected = kind == PlaceKind.HOME, onClick = { kind = PlaceKind.HOME }, label = { Text(stringResource(R.string.kind_home)) })
                    FilterChip(selected = kind == PlaceKind.WORK, onClick = { kind = PlaceKind.WORK }, label = { Text(stringResource(R.string.kind_work)) })
                    FilterChip(selected = kind == PlaceKind.OTHER, onClick = { kind = PlaceKind.OTHER }, label = { Text(stringResource(R.string.kind_other)) })
                }
                Text(stringResource(R.string.place_radius, radius.toInt()), style = MaterialTheme.typography.bodyMedium)
                Slider(value = radius, onValueChange = { radius = it }, valueRange = 80f..400f, steps = 15)
                if (!isNew) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        if (!p.anchor) OutlinedButton(onClick = { scope.launch { c.updatePlace(p.copy(ignored = true)) }; onDismiss() }) { Text(stringResource(R.string.place_ignore)) }
                        OutlinedButton(onClick = { confirmRemove = true }) { Text(stringResource(R.string.place_remove)) }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val updated = p.copy(name = name.trim().ifBlank { null }, kind = kind, radiusM = radius.toInt())
                scope.launch { c.saveAnchor(updated) }
                onDismiss()
            }) { Text(stringResource(if (p.anchor || isNew) R.string.save else R.string.place_make_anchor)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (confirmRemove) {
        ConfirmDialog(
            stringResource(R.string.place_remove), stringResource(R.string.place_remove_body), stringResource(R.string.place_remove),
            onConfirm = { scope.launch { c.removePlace(p.id) }; onDismiss() }, onDismiss = { confirmRemove = false },
        )
    }
}

/** One precise fix for "use my current location"; null after 20 s or without permission. */
@SuppressLint("MissingPermission")
private suspend fun currentLocation(ctx: android.content.Context): Pair<Double, Double>? {
    val fused = LocationServices.getFusedLocationProviderClient(ctx)
    val cts = CancellationTokenSource()
    val req = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY).setDurationMillis(20_000).setMaxUpdateAgeMillis(60_000).build()
    return withTimeoutOrNull(22_000) {
        suspendCancellableCoroutine { k ->
            fused.getCurrentLocation(req, cts.token).addOnCompleteListener { t ->
                val l = if (t.isSuccessful) t.result else null
                k.resume(l?.let { it.latitude to it.longitude })
            }
            k.invokeOnCancellation { cts.cancel() }
        }
    }
}
