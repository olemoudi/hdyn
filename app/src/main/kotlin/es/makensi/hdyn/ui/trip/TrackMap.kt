package es.makensi.hdyn.ui.trip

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
 * The trip's track on OpenStreetMap: pan and pinch freely (the list around it does not steal the drags),
 * the recentre button frames the whole trip again, the other one opens it full screen. Only composed once
 * the user opted in to map tiles.
 */
@Composable
fun TrackMapCard(trip: Trip, modes: ModeColors) {
    var recenter by remember { mutableIntStateOf(0) }
    var full by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(12.dp)).clipToBounds()) {
        TrackMap(trip, modes, recenter, Modifier.fillMaxSize())
        MapButtons(onRecenter = { recenter++ }, onExpand = { full = true }, Modifier.align(Alignment.TopEnd))
        Text(
            stringResource(R.string.map_attribution), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.BottomStart).padding(Spacing.s),
        )
    }
    if (full) FullScreenMap(onDismiss = { full = false }) { n, m -> TrackMap(trip, modes, n, m) }
}

@Composable
internal fun MapButtons(onRecenter: () -> Unit, onExpand: (() -> Unit)?, modifier: Modifier) {
    val colors = IconButtonDefaults.filledIconButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface,
    )
    androidx.compose.foundation.layout.Column(modifier.padding(Spacing.s)) {
        if (onExpand != null) {
            FilledIconButton(onClick = onExpand, shape = CircleShape, colors = colors, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Outlined.Fullscreen, stringResource(R.string.map_full_screen))
            }
        }
        FilledIconButton(onClick = onRecenter, shape = CircleShape, colors = colors, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Outlined.CenterFocusStrong, stringResource(R.string.map_recenter))
        }
    }
}

/** Any map, full screen; [map] is given the count of "frame it again" taps. */
@Composable
internal fun FullScreenMap(onDismiss: () -> Unit, map: @Composable (Int, Modifier) -> Unit) {
    var recenter by remember { mutableIntStateOf(0) }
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
                map(recenter, Modifier.fillMaxSize())
                FilledIconButton(
                    onClick = onDismiss, shape = CircleShape, modifier = Modifier.align(Alignment.TopStart).padding(Spacing.m).size(44.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest, contentColor = MaterialTheme.colorScheme.onSurface),
                ) { Icon(Icons.Outlined.Close, stringResource(R.string.back)) }
                MapButtons(onRecenter = { recenter++ }, onExpand = null, Modifier.align(Alignment.TopEnd).padding(Spacing.s))
                Text(
                    stringResource(R.string.map_attribution), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.BottomStart).padding(Spacing.m),
                )
            }
        }
    }
}

@Composable
private fun TrackMap(trip: Trip, modes: ModeColors, recenter: Int, modifier: Modifier) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember(trip.id, trip.track) {
        TrackHolder(
            context, dark, scheme.surfaceContainerHigh.toArgb(), scheme.outlineVariant.toArgb(), trip,
            colorOf = { modes.of(it).toArgb() }, ink = scheme.onSurface.toArgb(), ground = scheme.surface.toArgb(),
            stopColor = scheme.secondary.toArgb(),
        )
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
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); holder.map.onDetach() }
    }
    AndroidView(factory = { holder.frame }, update = { holder.recenter(recenter) }, modifier = modifier)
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
) {
    val map: MapView = OsmSetup.newMap(context, dark, loading, loadingLine)
    val frame = TouchOwningFrame(context).apply {
        addView(map, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }
    private val box: BoundingBox?
    private var shownRecenter = 0
    private val density = context.resources.displayMetrics.density

    init {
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
        map.overlays += Ends(start, end, stops, ink, ground, stopColor, density)
        box = if (all.size >= 2) BoundingBox.fromGeoPointsSafe(all) else null
        map.addOnFirstLayoutListener { _, _, _, _, _ -> frame() }
    }

    private fun frame(animated: Boolean = false) {
        val b = box ?: return
        // A short trip still shows its streets: never closer than zoom 17.
        map.zoomToBoundingBox(b.increaseByScale(1.15f), animated, (56 * density).toInt(), 17.0, null)
    }

    fun recenter(n: Int) {
        if (n != shownRecenter) { shownRecenter = n; frame(animated = true) }
    }
}

/** Start hollow, end filled (as on the map-less drawing), merged stops as small dots. */
private class Ends(
    private val start: GeoPoint, private val end: GeoPoint, private val stops: List<GeoPoint>,
    ink: Int, ground: Int, stopColor: Int, private val density: Float,
) : Overlay() {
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
