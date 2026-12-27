package es.makensi.hdyn.ui.places

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.DialogProperties
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.osmdroid.util.GeoPoint
import kotlin.coroutines.resume

/** What the picker hands back: a point and the radius chosen with it. */
data class PickedPoint(val lat: Double, val lon: Double, val radiusM: Int)

/**
 * The whole window: an OpenStreetMap map to tap a point on, address search, "where am I", the radius
 * under it. Behind the map opt-in: until the user turns tiles on, it explains what the map reveals and
 * loads nothing.
 */
@Composable
fun PlacePicker(
    initial: PickedPoint?,
    others: List<MapPlace>,
    onPicked: (PickedPoint) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val settings by c.settings.flow.collectAsState()
    var pin by remember { mutableStateOf(initial?.let { GeoPoint(it.lat, it.lon) }) }
    var radius by remember { mutableFloatStateOf((initial?.radiusM ?: 150).toFloat().coerceIn(es.makensi.hdyn.core.places.Places.MIN_RADIUS_M.toFloat(), 400f)) }
    var here by remember { mutableStateOf<GeoPoint?>(null) }
    var locating by remember { mutableStateOf(false) }
    var recenter by remember { mutableIntStateOf(0) }
    var flyToPin by remember { mutableIntStateOf(0) }

    fun locate(andCenter: Boolean) {
        if (!Permissions.fine(ctx) || locating) return
        locating = true
        scope.launch {
            currentLocation(ctx, precise = andCenter)?.let { here = GeoPoint(it.first, it.second) }
            locating = false
            if (andCenter && here != null) recenter++
        }
    }

    // The blue dot from the start, quietly, when the permission is already there.
    LaunchedEffect(settings.mapTiles) {
        if (settings.mapTiles) {
            DiagLog.i("Places", "map opened pin=${initial != null}")
            locate(andCenter = false)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Compose sizes a full-width dialog window to the whole display (2399 px) while the system frames it
        // between the bars (2209 px): the bottom of the content fell off screen. Letting the window cover the
        // bars makes the two agree; safeDrawingPadding below keeps the content out from under them.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.let { w ->
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    if (android.os.Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
                }
                if (android.os.Build.VERSION.SDK_INT < 30) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            }
        }
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            // The window fits between the system bars (a Dialog does not get reliable insets edge to edge).
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (!settings.mapTiles) {
                    MapConsent(onEnable = { scope.launch { c.settings.update { it.copy(mapTiles = true) } } }, onDismiss = onDismiss)
                    return@Column
                }
                // Clipped: osmdroid draws past its bounds otherwise, over the controls below.
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                    OsmMap(
                        pin = pin, radiusM = radius.toInt(), onPick = { pin = it }, heightDp = maxHeight.value,
                        here = here, others = others, recenter = recenter, flyToPin = flyToPin, modifier = Modifier.fillMaxSize(),
                    )
                    SearchBar(
                        onClose = onDismiss,
                        onFound = { p -> pin = GeoPoint(p.lat, p.lon); flyToPin++ },
                        modifier = Modifier.align(Alignment.TopCenter).padding(Spacing.m),
                    )
                    FilledIconButton(
                        onClick = { if (here != null) recenter++ else locate(andCenter = true) },
                        enabled = !locating && Permissions.fine(ctx),
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(Spacing.m).size(52.dp),
                    ) {
                        if (locating) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        else Icon(Icons.Outlined.MyLocation, stringResource(R.string.map_my_location))
                    }
                }
                Column(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(stringResource(R.string.map_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.place_radius, radius.toInt()), style = MaterialTheme.typography.bodyMedium)
                    // Well inside the screen and out of the system back gesture: at the edge the thumb could not be
                    // dragged to the smallest radius (the finger hit the phone's frame first).
                    Slider(
                        value = radius, onValueChange = { radius = it }, valueRange = es.makensi.hdyn.core.places.Places.MIN_RADIUS_M.toFloat()..400f, steps = 15,
                        modifier = Modifier.padding(horizontal = 48.dp).systemGestureExclusion(),
                    )
                    Button(
                        onClick = { pin?.let { onPicked(PickedPoint(it.latitude, it.longitude, radius.toInt())) } },
                        enabled = pin != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.map_use)) }
                }
            }
        }
    }
}

@Composable
private fun MapConsent(onEnable: () -> Unit, onDismiss: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(Spacing.xl), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Icon(Icons.Outlined.Map, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            Text(stringResource(R.string.map_consent_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.map_consent_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.map_consent_alt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                Button(onClick = onEnable) { Text(stringResource(R.string.map_consent_yes)) }
            }
        }
    }
}

@Composable
private fun SearchBar(onClose: () -> Unit, onFound: (FoundPlace) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<SearchOutcome?>(null) }

    fun run() {
        if (query.isBlank() || searching) return
        focus.clearFocus()
        searching = true
        scope.launch {
            outcome = searchPlaces(ctx, query)
            searching = false
            (outcome as? SearchOutcome.Found)?.places?.singleOrNull()?.let { onFound(it); outcome = null }
        }
    }

    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp, shadowElevation = 4.dp, modifier = modifier.fillMaxWidth()) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, stringResource(R.string.cancel)) }
                TextField(
                    value = query, onValueChange = { query = it.take(120); outcome = null }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.map_search_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { run() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    modifier = Modifier.weight(1f),
                )
                if (searching) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(Spacing.m).size(20.dp))
                else IconButton(onClick = { run() }, enabled = query.isNotBlank()) { Icon(Icons.Outlined.Search, stringResource(R.string.map_search_hint)) }
            }
            when (val o = outcome) {
                null -> Unit
                SearchOutcome.Unavailable -> Note(stringResource(R.string.map_search_unavailable))
                is SearchOutcome.Found -> if (o.places.isEmpty()) Note(stringResource(R.string.map_search_none)) else o.places.forEach { p ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().clickable { onFound(p); outcome = null }.padding(horizontal = Spacing.l, vertical = Spacing.s)) {
                        Text(p.label, style = MaterialTheme.typography.bodyLarge)
                        p.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s))
}

/** One fix for the user's own request; null after ~20 s or without permission. [precise] = GPS. */
@SuppressLint("MissingPermission")
internal suspend fun currentLocation(ctx: Context, precise: Boolean = true): Pair<Double, Double>? {
    if (!Permissions.fine(ctx)) return null
    val fused = LocationServices.getFusedLocationProviderClient(ctx)
    val cts = CancellationTokenSource()
    val req = CurrentLocationRequest.Builder()
        .setPriority(if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY)
        .setDurationMillis(20_000).setMaxUpdateAgeMillis(if (precise) 60_000 else 10 * 60_000).build()
    return withTimeoutOrNull(22_000) {
        suspendCancellableCoroutine { k ->
            fused.getCurrentLocation(req, cts.token).addOnCompleteListener { t ->
                val l = if (t.isSuccessful) t.result else null
                if (k.isActive) k.resume(l?.let { it.latitude to it.longitude })
            }
            k.invokeOnCancellation { cts.cancel() }
        }
    }
}
