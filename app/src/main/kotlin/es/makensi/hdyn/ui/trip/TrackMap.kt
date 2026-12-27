package es.makensi.hdyn.ui.trip

import androidx.compose.runtime.key
import org.osmdroid.events.ZoomEvent
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.MapListener
import es.makensi.hdyn.ui.LocalKept
import es.makensi.hdyn.ui.map.TwoFingerFrame
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Add
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import android.view.MotionEvent
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.widget.FrameLayout
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import es.makensi.hdyn.R
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.ui.map.OsmSetup
import es.makensi.hdyn.ui.map.TouchOwningFrame
import es.makensi.hdyn.ui.theme.ModeColors
import es.makensi.hdyn.ui.theme.Spacing
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline

/** The pieces of a track, each with the mode of the leg it belongs to (consecutive pieces share their joint). */
internal fun trackSegments(trip: Trip): List<Pair<Mode, List<GeoPoint>>> {
    val pts = TrackCodec.decode(trip.track)
    if (pts.size < 2) return emptyList()
    val out = ArrayList<Pair<Mode, MutableList<GeoPoint>>>()
    for (i in 1 until pts.size) {
        val mid = (pts[i - 1].tS + pts[i].tS) / 2
        val mode = (trip.legs.firstOrNull { mid in it.fromS..it.toS } ?: trip.legs.lastOrNull())?.mode ?: trip.effectiveMode
        val a = GeoPoint(pts[i - 1].lat, pts[i - 1].lon)
        val b = GeoPoint(pts[i].lat, pts[i].lon)
        if (out.isEmpty() || out.last().first != mode) out += mode to mutableListOf(a, b) else out.last().second += b
    }
    return out
}

/**
 * The trip's track on OpenStreetMap: a tap opens it full screen, two fingers move it in place. Only composed once
 * the user opted in to map tiles.
 */
@Composable
fun TrackMapCard(trip: Trip, modes: ModeColors) {
    var recenter by remember { mutableIntStateOf(0) }
    var full by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(mapHeight()).clip(RoundedCornerShape(Spacing.m)).clipToBounds()) {
        TrackMap(trip, modes, recenter, mapState("track"), Modifier.fillMaxSize()) { full = true }
        MapButtons(onRecenter = { recenter++ }, onExpand = { full = true }, Modifier.align(Alignment.TopEnd))
        MapAttribution(Modifier.align(Alignment.BottomStart))
    }
    if (full) FullScreenMap("track", onDismiss = { full = false }) { state, n, m -> TrackMap(trip, modes, n, state, m, onTap = null) }
}

/** Half the screen: enough to read, and the page still shows there is more below. */
@Composable
internal fun mapHeight(): Dp = (LocalConfiguration.current.screenHeightDp / 2).coerceIn(240, 560).dp

@Composable
internal fun MapAttribution(modifier: Modifier) {
    Text(
        stringResource(R.string.map_attribution), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.padding(Spacing.s),
    )
}

@Composable
private fun MapButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick, shape = CircleShape, modifier = Modifier.size(Spacing.touch),
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface),
    ) { Icon(icon, label) }
}

@Composable
internal fun MapButtons(onRecenter: () -> Unit, onExpand: () -> Unit, modifier: Modifier) {
    Column(modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        MapButton(Icons.Outlined.Fullscreen, stringResource(R.string.map_full_screen), onExpand)
        MapButton(Icons.Outlined.CenterFocusStrong, stringResource(R.string.map_recenter), onRecenter)
    }
}

/** Where a map looks once the user has moved it: it survives leaving the screen, and opens there on the way back. */
class MapState {
    var map: MapView? = null
    /** Moved by hand since it was last framed. */
    var touched = false
    private var camera: Triple<Double, Double, Double>? = null

    fun watch(m: MapView) {
        map = m
        touched = false
        m.addMapListener(object : MapListener {
            override fun onScroll(e: ScrollEvent?): Boolean { note(); return false }
            override fun onZoom(e: ZoomEvent?): Boolean { note(); return false }
        })
    }

    fun release(m: MapView) { if (map === m) map = null }

    private fun note() { if (touched) map?.let { camera = Triple(it.mapCenter.latitude, it.mapCenter.longitude, it.zoomLevelDouble) } }

    /** Back to the framing worked out for it. */
    fun forget() { touched = false; camera = null }

    /** Puts [m] where the user left it; false when they had not moved it. */
    fun restore(m: MapView): Boolean {
        val (lat, lon, zoom) = camera ?: return false
        m.controller.setZoom(zoom)
        m.controller.setCenter(GeoPoint(lat, lon))
        return true
    }
}

/** The state of the map that shows [key] on this screen. */
@Composable
fun mapState(key: Any): MapState {
    val kept = LocalKept.current
    return remember(kept, key) { kept.getOrPut("map:$key") { MapState() } as MapState }
}

/**
 * Any map, full screen: one finger moves it, the buttons are where the thumb is. [map] is given the count of
 * "frame it again" taps; [bottom] says what was touched.
 */
@Composable
internal fun FullScreenMap(key: Any, onDismiss: () -> Unit, bottom: @Composable () -> Unit = {}, map: @Composable (MapState, Int, Modifier) -> Unit) {
    var recenter by remember { mutableIntStateOf(0) }
    val state = mapState("full $key")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Same window fix as the place picker: let the dialog cover the bars so its size matches its frame.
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
            Box(Modifier.fillMaxSize().safeDrawingPadding().clipToBounds()) {
                map(state, recenter, Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.TopStart).padding(Spacing.l)) { MapButton(Icons.Outlined.Close, stringResource(R.string.back), onDismiss) }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        MapAttribution(Modifier.weight(1f))
                        Column(Modifier.padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            MapButton(Icons.Outlined.Add, stringResource(R.string.map_zoom_in)) { state.touched = true; state.map?.controller?.zoomIn() }
                            MapButton(Icons.Outlined.Remove, stringResource(R.string.map_zoom_out)) { state.touched = true; state.map?.controller?.zoomOut() }
                            MapButton(Icons.Outlined.CenterFocusStrong, stringResource(R.string.map_recenter)) { recenter++ }
                        }
                    }
                    bottom()
                }
            }
        }
    }
}

@Composable
private fun TrackMap(trip: Trip, modes: ModeColors, recenter: Int, state: MapState, modifier: Modifier, onTap: (() -> Unit)?) {
    val tap by rememberUpdatedState(onTap)
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember(trip.id, trip.track) {
        TrackHolder(
            context, dark, scheme.surfaceContainerHigh.toArgb(), scheme.outlineVariant.toArgb(), trip,
            colorOf = { modes.of(it).toArgb() }, ink = scheme.onSurface.toArgb(), ground = scheme.surface.toArgb(),
            stopColor = scheme.secondary.toArgb(), onTap = if (onTap == null) null else ({ tap?.invoke() }), state = state)
    }
    DisposableEffect(lifecycleOwner, holder) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> holder.map.onResume()
                Lifecycle.Event.ON_PAUSE -> holder.map.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); state.release(holder.map); holder.map.onDetach() }
    }
    // A corrected trip is another map: the view goes with its holder.
    key(holder) { AndroidView(factory = { holder.frame }, update = { holder.recenter(recenter) }, modifier = modifier) }
}

private class TrackHolder(
    context: Context,
    dark: Boolean,
    loading: Int,
    loadingLine: Int,
    trip: Trip,
    colorOf: (Mode) -> Int,
    ink: Int,
    ground: Int,
    stopColor: Int,
    onTap: (() -> Unit)?,
    private val state: MapState,
) {
    val map: MapView = OsmSetup.newMap(context, dark, loading, loadingLine)
    /** With [onTap] it is part of a page: see [TwoFingerFrame]. */
    val frame = (if (onTap != null) TwoFingerFrame(context) { state.touched = true } else TouchOwningFrame(context) { state.touched = true }).apply {
        addView(map, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }
    private val box: BoundingBox?
    private var shownRecenter = 0
    private val density = context.resources.displayMetrics.density

    init {
        state.watch(map)
        val segments = trackSegments(trip)
        for ((mode, pts) in segments) {
            map.overlays += Polyline(map).apply {
                setPoints(pts)
                outlinePaint.color = colorOf(mode)
                outlinePaint.strokeWidth = 5f * density
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                setOnClickListener { _, _, _ -> false }
                infoWindow = null
            }
        }
        val all = segments.flatMap { it.second }
        val start = all.firstOrNull() ?: GeoPoint(trip.fromLat, trip.fromLon)
        val end = all.lastOrNull() ?: GeoPoint(trip.toLat, trip.toLon)
        val stops = trip.stops.map { GeoPoint(it.lat, it.lon) }
        map.overlays += Ends(start, end, stops, ink, ground, stopColor, density, onTap)
        box = if (all.size >= 2) BoundingBox.fromGeoPointsSafe(all) else null
        map.addOnFirstLayoutListener { _, _, _, _, _ -> if (!state.restore(map)) frame() }
    }

    private fun frame(animated: Boolean = false) {
        val b = box ?: return
        // A short trip still shows its streets: never closer than zoom 17.
        map.zoomToBoundingBox(b.increaseByScale(1.15f), animated, (56 * density).toInt(), 17.0, null)
    }

    fun recenter(n: Int) {
        if (n != shownRecenter) { shownRecenter = n; state.forget(); frame(animated = true) }
    }
}

/** Start hollow, end filled (as on the map-less drawing), merged stops as small dots. */
private class Ends(
    private val start: GeoPoint, private val end: GeoPoint, private val stops: List<GeoPoint>,
    ink: Int, ground: Int, stopColor: Int, private val density: Float, private val onTap: (() -> Unit)?,
) : Overlay() {
    override fun onSingleTapUp(e: MotionEvent, map: MapView): Boolean = onTap?.let { it(); true } ?: false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL }
    private val hollow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ground; style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.STROKE; strokeWidth = 2.5f * density }
    private val stop = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = stopColor; style = Paint.Style.FILL }
    private val p = Point()

    override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val r = 7 * density
        for (s in stops) { map.projection.toPixels(s, p); c.drawCircle(p.x.toFloat(), p.y.toFloat(), 4.5f * density, stop) }
        map.projection.toPixels(start, p); c.drawCircle(p.x.toFloat(), p.y.toFloat(), r, hollow); c.drawCircle(p.x.toFloat(), p.y.toFloat(), r, ring)
        map.projection.toPixels(end, p); c.drawCircle(p.x.toFloat(), p.y.toFloat(), r, fill)
    }
}
