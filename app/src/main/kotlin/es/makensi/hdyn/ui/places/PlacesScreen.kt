package es.makensi.hdyn.ui.places

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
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
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.data.SharedPoint
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.ui.components.ConfirmDialog
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InsightCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.duration
import androidx.compose.foundation.clickable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.mutableLongStateOf
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.launch

private fun kindIcon(p: Place): ImageVector = when {
    p.anchor && p.kind == PlaceKind.HOME -> Icons.Outlined.Home
    p.anchor && p.kind == PlaceKind.WORK -> Icons.Outlined.Work
    else -> Icons.Outlined.Place
}

/** Edit target: an existing place or a new anchor at a position. */
internal data class Editing(val place: Place, val isNew: Boolean)

/** The map is open for [draft]; [backToDialog]: it was opened from the place dialog, so cancelling returns there. */
internal data class Picking(val draft: Place, val isNew: Boolean, val backToDialog: Boolean)

/** The place dialog and its map, one at a time, over whichever screen asked: the list or a place's own. */
internal class PlaceEditor {
    var editing by mutableStateOf<Editing?>(null)
    var picking by mutableStateOf<Picking?>(null)
    fun edit(place: Place, isNew: Boolean) { picking = null; editing = Editing(place, isNew) }
}

/** [onGone]: the place was removed or marked as not a place. */
@Composable
internal fun PlaceEditorDialogs(editor: PlaceEditor, places: List<Place>, onGone: () -> Unit = {}) {
    editor.editing?.let { e ->
        PlaceDialog(e.place, e.isNew, onDismiss = { editor.editing = null }, onGone = { editor.editing = null; onGone() }, onOpenMap = { draft ->
            editor.editing = null
            editor.picking = Picking(draft, e.isNew, backToDialog = true)
        })
    }
    editor.picking?.let { pk ->
        val isSet = !(pk.draft.lat == 0.0 && pk.draft.lon == 0.0)
        PlacePicker(
            initial = if (isSet) PickedPoint(pk.draft.lat, pk.draft.lon, pk.draft.radiusM) else null,
            others = places.filter { it.id != pk.draft.id }.map { MapPlace(it.lat, it.lon, it.radiusM, it.anchor) },
            onPicked = { pt -> editor.edit(pk.draft.copy(lat = pt.lat, lon = pt.lon, radiusM = pt.radiusM), pk.isNew) },
            onDismiss = { if (pk.backToDialog) editor.edit(pk.draft, pk.isNew) else editor.picking = null },
        )
    }
}

@Composable
fun PlacesScreen(nav: es.makensi.hdyn.ui.Nav) {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val analysis by c.analysis.collectAsState()
    val places = analysis.knowledge.places.filter { !it.ignored }
    val anchors = places.filter { it.anchor }
    val frequent = places.filter { !it.anchor && Places.isKnown(it) }.sortedByDescending { it.visits }
    val occasional = places.filter { !it.anchor && !Places.isKnown(it) }.sortedByDescending { it.lastSeen }
    var showOccasional by rememberSaveable { mutableStateOf(false) }
    val editor = remember { PlaceEditor() }
    var locating by remember { mutableStateOf(false) }
    var locateFailed by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(false) }
    val shared by c.sharedPoints.flow.collectAsState()

    fun newAnchor(lat: Double, lon: Double, radiusM: Int = 150, name: String? = null) =
        Place(id = c.newPlaceId(), lat = lat, lon = lon, radiusM = radiusM, anchor = true, name = name)

    // A point shared from another app (or pasted, or a suggested spot): straight into a new anchor's dialog.
    // A place to edit (a suggestion's "save it"): its dialog.
    LaunchedEffect(shared) {
        when (val p = shared) {
            is SharedPoint.Found -> {
                editor.edit(newAnchor(p.lat, p.lon, name = p.label), isNew = true)
                c.sharedPoints.consume()
            }
            is SharedPoint.EditPlace -> {
                analysis.knowledge.places.firstOrNull { it.id == p.id }?.let { editor.edit(it, isNew = false) }
                c.sharedPoints.consume()
            }
            else -> Unit
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); now = System.currentTimeMillis() } }
    val stats = remember(analysis.knowledge, now) { c.placeStats(now) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            item {
                Text(stringResource(R.string.tab_places), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = Spacing.xl))
                Text(stringResource(R.string.places_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val week = es.makensi.hdyn.core.analysis.PlaceTime.thisWeek(stats).mapNotNull { (id, s) -> places.firstOrNull { it.id == id }?.let { it to s } }
            items(analysis.insights.filter { it.where == Insight.Where.PLACES }, key = { it.id }) { InsightCard(it, nav) }
            if (week.isNotEmpty()) item { WeekCard(week) { nav.open(es.makensi.hdyn.ui.Detail.PlaceD(it)) } }
            item { SectionTitle(stringResource(R.string.places_anchors)) }
            if (analysis.ready && anchors.isEmpty()) item { Text(stringResource(R.string.places_no_anchors), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            itemsIndexed(anchors, key = { _, p -> p.id }) { i, p -> PlaceRow(p, i > 0, places, stats[p.id]?.thisWeekS) { nav.open(es.makensi.hdyn.ui.Detail.PlaceD(p.id)) } }
            item { SectionTitle(stringResource(R.string.places_learnt)) }
            if (analysis.ready && frequent.isEmpty()) {
                item { EmptyState(Icons.Outlined.Place, stringResource(R.string.places_empty_title), stringResource(R.string.places_empty_body)) }
            }
            itemsIndexed(frequent, key = { _, p -> p.id }) { i, p -> PlaceRow(p, i > 0, places, stats[p.id]?.thisWeekS) { nav.open(es.makensi.hdyn.ui.Detail.PlaceD(p.id)) } }
            if (occasional.isNotEmpty()) {
                item {
                    TextButton(onClick = { showOccasional = !showOccasional }) {
                        Text(pluralStringResource(if (showOccasional) R.plurals.places_hide_occasional else R.plurals.places_show_occasional, occasional.size, occasional.size))
                    }
                }
                if (showOccasional) itemsIndexed(occasional, key = { _, p -> p.id }) { i, p -> PlaceRow(p, i > 0, places, stats[p.id]?.thisWeekS) { nav.open(es.makensi.hdyn.ui.Detail.PlaceD(p.id)) } }
            }
            item { Spacer(Modifier.height(96.dp)) }
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(Spacing.l)) {
            ExtendedFloatingActionButton(
                onClick = { addMenu = true },
                icon = { if (locating) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(20.dp)) else Icon(Icons.Outlined.Add, null) },
                text = { Text(stringResource(if (locating) R.string.places_locating else R.string.places_add)) },
            )
            DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.places_add_here)) },
                    leadingIcon = { Icon(Icons.Outlined.MyLocation, null) },
                    enabled = !locating,
                    onClick = {
                        addMenu = false
                        if (!Permissions.fine(ctx)) { locateFailed = true; return@DropdownMenuItem }
                        locating = true
                        scope.launch {
                            val loc = currentLocation(ctx)
                            locating = false
                            if (loc == null) locateFailed = true else editor.edit(newAnchor(loc.first, loc.second), isNew = true)
                        }
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.places_add_map)) },
                    leadingIcon = { Icon(Icons.Outlined.Map, null) },
                    onClick = { addMenu = false; editor.picking = Picking(newAnchor(0.0, 0.0), isNew = true, backToDialog = false) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.places_add_paste)) },
                    leadingIcon = { Icon(Icons.Outlined.ContentPaste, null) },
                    onClick = { addMenu = false; pasting = true },
                )
                HorizontalDivider()
                Text(
                    stringResource(R.string.places_share_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s).widthIn(max = 260.dp),
                )
            }
        }
    }
    PlaceEditorDialogs(editor, places)
    if (pasting) PasteDialog(onDismiss = { pasting = false }, onSubmit = { text -> pasting = false; c.sharedPoints.accept(text, "paste") })
    when (val sp = shared) {
        SharedPoint.Resolving -> AlertDialog(
            onDismissRequest = { c.sharedPoints.consume() },
            text = { Row(horizontalArrangement = Arrangement.spacedBy(Spacing.m), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.height(20.dp)); Text(stringResource(R.string.shared_resolving))
            } },
            confirmButton = { TextButton(onClick = { c.sharedPoints.consume() }) { Text(stringResource(R.string.cancel)) } },
        )
        is SharedPoint.Failed -> AlertDialog(
            onDismissRequest = { c.sharedPoints.consume() },
            text = { Text(stringResource(if (sp.unreachable) R.string.shared_unreachable else R.string.shared_failed)) },
            confirmButton = { TextButton(onClick = { c.sharedPoints.consume() }) { Text(stringResource(R.string.close)) } },
        )
        else -> Unit
    }
    if (locateFailed) {
        AlertDialog(
            onDismissRequest = { locateFailed = false },
            text = { Text(stringResource(R.string.places_locate_failed)) },
            confirmButton = { TextButton(onClick = { locateFailed = false }) { Text(stringResource(R.string.close)) } },
        )
    }
}

/** Where this week's time went, place by place (top five). */
@Composable
private fun WeekCard(week: List<Pair<Place, Long>>, onOpen: (String) -> Unit) {
    HCard {
        Text(stringResource(R.string.places_week_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val max = week.first().second.coerceAtLeast(1)
        for ((p, s) in week.take(5)) {
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(p.id) }.padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                Text(placeName(p), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.4f), maxLines = 1)
                LinearProgressIndicator(
                    progress = { s.toFloat() / max }, modifier = Modifier.weight(0.4f),
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {},
                )
                Text(duration(s), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.25f))
            }
        }
    }
}

@Composable
private fun PlaceRow(p: Place, divider: Boolean, all: List<Place>, weekS: Long?, onClick: () -> Unit) {
    val guess = remember(p, all) { Places.guessKind(p, all) }
    Column {
        if (divider) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = Spacing.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Icon(kindIcon(p), null, tint = if (p.anchor) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(placeName(p), style = MaterialTheme.typography.titleMedium)
                Text(
                    pluralStringResource(R.plurals.place_visits, p.visits, p.visits) +
                        (weekS?.takeIf { it >= 60 }?.let { " · " + stringResource(R.string.place_week_time, duration(it)) } ?: "") +
                        (habit(p)?.let { " · $it" } ?: ""),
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
    val partText = stringResource(
        when (part) { 0 -> R.string.habit_night; 1 -> R.string.habit_morning; 2 -> R.string.habit_afternoon; else -> R.string.habit_evening },
    )
    return when (days) {
        0..4 -> stringResource(R.string.habit_line, stringResource(R.string.habit_weekdays), partText)
        5..6 -> stringResource(R.string.habit_line, stringResource(R.string.habit_weekends), partText)
        else -> stringResource(R.string.habit_line_any_day, partText)
    }
}

@Composable
private fun PlaceDialog(p: Place, isNew: Boolean, onDismiss: () -> Unit, onGone: () -> Unit, onOpenMap: (Place) -> Unit) {
    val c = LocalContext.current.container
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(p.name ?: "") }
    var kind by remember { mutableStateOf(p.kind) }
    var radius by remember { mutableFloatStateOf(p.radiusM.toFloat().coerceIn(80f, 400f)) }
    var confirmRemove by remember { mutableStateOf(false) }
    // Asked in the same dialog, in place of the form (which keeps what was typed), never in a second one over it.
    if (confirmRemove) {
        ConfirmDialog(
            stringResource(R.string.place_remove), stringResource(R.string.place_remove_body), stringResource(R.string.place_remove),
            onConfirm = { c.edit("place removed") { removePlace(p.id) }; onGone() }, onDismiss = { confirmRemove = false },
        )
        return
    }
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
                OutlinedButton(onClick = { onOpenMap(p.copy(name = name.trim().ifBlank { null }, kind = kind, radiusM = radius.toInt())) }) {
                    Icon(Icons.Outlined.Map, null, modifier = Modifier.padding(end = Spacing.s))
                    Text(stringResource(R.string.place_on_map))
                }
                if (!isNew) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        if (!p.anchor) OutlinedButton(onClick = { c.edit("place ignored") { updatePlace(p.copy(ignored = true)) }; onGone() }) { Text(stringResource(R.string.place_ignore)) }
                        OutlinedButton(onClick = { confirmRemove = true }) { Text(stringResource(R.string.place_remove)) }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val updated = p.copy(name = name.trim().ifBlank { null }, kind = kind, radiusM = radius.toInt())
                c.edit(if (isNew) "new anchor" else if (p.anchor) "anchor" else "learnt place made anchor") { saveAnchor(updated) }
                onDismiss()
            }) { Text(stringResource(if (p.anchor || isNew) R.string.save else R.string.place_make_anchor)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A link or coordinates typed or pasted by hand; the same reader as "Share → HDYN". */
@Composable
private fun PasteDialog(onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var text by remember { mutableStateOf(clipboard.getText()?.text?.takeIf { es.makensi.hdyn.core.geo.GeoLinks.parse(it) != es.makensi.hdyn.core.geo.GeoLinks.Nothing }?.take(500) ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.paste_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedTextField(value = text, onValueChange = { text = it.take(500) }, label = { Text(stringResource(R.string.paste_label)) }, maxLines = 4)
                Text(stringResource(R.string.places_share_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClick = { onSubmit(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.paste_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
