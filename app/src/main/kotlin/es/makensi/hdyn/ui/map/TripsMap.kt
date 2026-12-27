package es.makensi.hdyn.ui.map

import androidx.compose.runtime.key
import es.makensi.hdyn.ui.trip.mapState
import es.makensi.hdyn.ui.trip.mapHeight
import es.makensi.hdyn.ui.trip.MapState
import es.makensi.hdyn.ui.trip.MapAttribution
import es.makensi.hdyn.ui.components.tripTitle
import es.makensi.hdyn.ui.components.tripDay
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.distance
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.util.TypedValue
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Explore
import es.makensi.hdyn.core.analysis.Paths
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.modeLabel
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.ModeColors
import es.makensi.hdyn.ui.theme.Spacing
import es.makensi.hdyn.ui.trip.FullScreenMap
import es.makensi.hdyn.ui.trip.MapButtons
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import kotlin.math.log2

@Immutable
data class DrawnLine(val points: List<GeoPoint>, val mode: Mode, val count: Int, val source: Explore.Line)

/** [strong]: a place with a name; the rest are hollow and give way to its label. [current]: the one the screen is about, in the accent colour and over the others. */
@Immutable
data class DrawnPlace(val id: String, val at: GeoPoint, val name: String, val strong: Boolean, val current: Boolean = false)

/** Lines ready to draw (decoded off the main thread) and what to frame. */
@Immutable
data class DrawnTrips(val lines: List<DrawnLine>, val frame: List<GeoPoint>) {
    companion object {
        fun of(lines: List<Explore.Line>): DrawnTrips {
            val drawn = lines.mapNotNull { l ->
                val pts = TrackCodec.decode(l.trip.track).map { GeoPoint(it.lat, it.lon) }
                if (pts.size < 2) null else DrawnLine(pts, Paths.family(l.trip.effectiveMode), l.count, l)
            }
            val framed = Explore.framed(lines).toSet()
            return DrawnTrips(drawn, drawn.filter { it.source in framed }.flatMap { it.points })
        }
    }
}

@Composable
fun drawnPlaces(places: List<Place>, current: String? = null): List<DrawnPlace> =
    places.map { DrawnPlace(it.id, GeoPoint(it.lat, it.lon), placeName(it), it.anchor || !it.name.isNullOrBlank() || it.id == current, it.id == current) }

/**
 * Trips and places together: on OpenStreetMap once the user opted in (pan, pinch, full screen, tap a place or a
 * line to open it), as a plain drawing of the same shapes otherwise. The space is the same from the start.
 * [key]: what the map shows; another key is another map, with its own place to look at.
 */
@Composable
fun TripsMapCard(
    key: Any, trips: DrawnTrips, places: List<DrawnPlace>, onPlace: (String) -> Unit, onLine: (Explore.Line) -> Unit,
) {
    val height = mapHeight()
    val settings by LocalContext.current.container.settings.flow.collectAsState()
    var recenter by remember { mutableIntStateOf(0) }
    var full by rememberSaveable { mutableStateOf(false) }
    // The place ("p:" + id) or the line ("l:" + its trip) touched on the full screen map.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        if (settings.mapTiles) {
            Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(Spacing.m)).clipToBounds()) {
                TripsMap(trips, places, null, {}, recenter, mapState(key), onExpand = { full = true }, Modifier.fillMaxSize())
                MapButtons(onRecenter = { recenter++ }, onExpand = { full = true }, Modifier.align(Alignment.TopEnd))
                MapAttribution(Modifier.align(Alignment.BottomStart))
            }
        } else HCard {
            TripsSketch(trips, places, Modifier.fillMaxWidth().height(height))
            TextButton(onClick = { ask = true }) { Text(stringResource(R.string.trip_show_on_map)) }
        }
        ModeLegend(trips.lines.map { it.mode }.distinct().sortedBy { it.ordinal })
    }
    // Opening a detail keeps the full screen map, where it was looking and what was touched: back returns to it.
    if (full) FullScreenMap(
        key,
        onDismiss = { full = false; picked = null },
        bottom = {
            val place = picked?.takeIf { it.startsWith("p:") }?.let { id -> places.firstOrNull { it.id == id.drop(2) } }
            val line = picked?.takeIf { it.startsWith("l:") }?.let { id -> trips.lines.firstOrNull { it.source.trip.id == id.drop(2) } }
            if (place != null) Touched(place.name, null, stringResource(R.string.map_see_place)) { onPlace(place.id) }
            else if (line != null) TouchedLine(line) { onLine(line.source) }
        },
    ) { state, n, m -> TripsMap(trips, places, picked, { picked = it }, n, state, onExpand = null, m) }
    if (ask) MapConsentDialog(onDismiss = { ask = false })
}

@Composable
private fun TouchedLine(l: DrawnLine, onOpen: () -> Unit) {
    val analysis by LocalContext.current.container.analysis.collectAsState()
    val places = remember(analysis.knowledge) { analysis.knowledge.places.associateBy { it.id } }
    val t = l.source.trip
    val route = l.source.routeKey != null
    val what = if (route) pluralStringResource(R.plurals.route_trips, l.count, l.count) else tripDay(t.start) + " · " + duration(t.durationS)
    Touched(tripTitle(t, places), modeLabel(l.mode) + " · " + distance(t.distanceM) + " · " + what, stringResource(if (route) R.string.map_see_route else R.string.map_see_trip), onOpen)
}

/** What was touched on the map, and the way to its screen. */
@Composable
private fun Touched(title: String, subtitle: String?, action: String, onOpen: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(Spacing.cardRadius), modifier = Modifier.fillMaxWidth().padding(start = Spacing.l, end = Spacing.l, bottom = Spacing.l)) {
        Row(Modifier.padding(Spacing.l), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Button(onClick = onOpen) { Text(action) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModeLegend(modes: List<Mode>) {
    if (modes.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.l)) {
        modes.forEach { m ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Box(Modifier.size(width = Spacing.l, height = Spacing.xs).background(Hdyn.modes.of(m), CircleShape))
                Text(modeLabel(m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The one opt-in to map images: OSM's servers see the areas looked at. */
@Composable
fun MapConsentDialog(onDismiss: () -> Unit) {
    val c = LocalContext.current.container
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_consent_title)) },
        text = { Text(stringResource(R.string.map_consent_body)) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); c.edit("map tiles on") { settings.update { s -> s.copy(mapTiles = true) } } }) { Text(stringResource(R.string.map_consent_yes)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** More trips, a wider line: 3 dp for one, up to 9. */
private fun widthDp(count: Int): Float = (3f + 1.2f * log2(count.toFloat())).coerceAtMost(9f)

/** Whose label gets the room: the screen's own place, then those with a name. */
private val FIRST = compareByDescending<DrawnPlace> { it.current }.thenByDescending { it.strong }

private fun shortName(n: String) = if (n.length > 22) n.take(21) + "…" else n

/** Without map images: the same lines and places, to scale, fitted to the box. */
@Composable
private fun TripsSketch(trips: DrawnTrips, places: List<DrawnPlace>, modifier: Modifier) {
    val modes = Hdyn.modes
    val ink = MaterialTheme.colorScheme.onSurface
    val ground = MaterialTheme.colorScheme.surfaceContainer
    val frame = trips.frame.ifEmpty { places.map { it.at } }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(color = ink)
    val accent = MaterialTheme.colorScheme.primary
    val currentStyle = MaterialTheme.typography.labelLarge.copy(color = MaterialTheme.colorScheme.onPrimary)
    androidx.compose.foundation.Canvas(modifier.clipToBounds()) {
        if (frame.isEmpty()) return@Canvas
        val lat0 = frame[0].latitude; val lon0 = frame[0].longitude
        fun xy(p: GeoPoint) = Geo.toXY(p.latitude, p.longitude, lat0, lon0)
        val f = frame.map(::xy)
        val minX = f.minOf { it.first }; val maxX = f.maxOf { it.first }
        val minY = f.minOf { it.second }; val maxY = f.maxOf { it.second }
        val pad = 16.dp.toPx()
        val scale = minOf((size.width - 2 * pad) / (maxX - minX).coerceAtLeast(200.0), (size.height - 2 * pad) / (maxY - minY).coerceAtLeast(200.0))
        fun at(p: GeoPoint) = xy(p).let { (x, y) ->
            Offset((size.width / 2 + (x - (minX + maxX) / 2) * scale).toFloat(), (size.height / 2 - (y - (minY + maxY) / 2) * scale).toFloat())
        }
        for (l in trips.lines.asReversed()) {
            val path = Path().apply { l.points.forEachIndexed { i, p -> at(p).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } }
            drawPath(path, modes.of(l.mode).copy(alpha = 0.8f), style = Stroke(widthDp(l.count).dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val taken = ArrayList<Rect>()
        for (p in places.sortedWith(FIRST)) {
            val c = at(p.at)
            val label = measurer.measure(shortName(p.name), if (p.current) currentStyle else style, maxLines = 1)
            // To the right of its dot, or to the left when it would be cut.
            val gap = (if (p.current) 20 else 10).dp.toPx()
            val right = c.x + gap
            val box = Rect(Offset(if (right + label.size.width + 6.dp.toPx() <= size.width) right else c.x - gap - label.size.width, c.y - label.size.height / 2f), Size(label.size.width.toFloat(), label.size.height.toFloat()))
            if (taken.none { it.overlaps(box) }) {
                val pill = if (p.current) box.inflate(6.dp.toPx()) else box
                taken += pill
                drawRoundRect(if (p.current) accent else ground.copy(alpha = 0.8f), pill.topLeft, pill.size, CornerRadius((if (p.current) 8 else 4).dp.toPx()))
                drawText(label, topLeft = box.topLeft)
            }
            if (p.current) {
                drawCircle(ink, 11.dp.toPx(), c); drawCircle(accent, 8.dp.toPx(), c)
                continue
            }
            if (places.any { it.current && (at(it.at) - c).getDistance() < 14.dp.toPx() }) continue // under the current one
            drawCircle(ground, 7.dp.toPx(), at(p.at))
            drawCircle(ink, if (p.strong) 5.dp.toPx() else 4.dp.toPx(), at(p.at), style = if (p.strong) androidx.compose.ui.graphics.drawscope.Fill else Stroke(2.dp.toPx()))
        }
    }
}

@Composable
private fun TripsMap(
    trips: DrawnTrips, places: List<DrawnPlace>, picked: String?, onPick: (String?) -> Unit, recenter: Int, state: MapState, onExpand: (() -> Unit)?, modifier: Modifier,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val modes = Hdyn.modes
    val pick by rememberUpdatedState(onPick)
    val expand by rememberUpdatedState(onExpand)
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember(dark) {
        TripsHolder(
            context, onExpand != null, dark, scheme.surfaceContainerHigh.toArgb(), scheme.outlineVariant.toArgb(), modes, scheme.onSurface.toArgb(), scheme.surface.toArgb(), scheme.primary.toArgb(), scheme.onPrimary.toArgb(),
            onPick = { pick(it) }, onExpand = { expand?.invoke() },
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
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); holder.state?.release(holder.map); holder.map.onDetach() }
    }
    key(holder) { AndroidView(factory = { holder.frame }, update = { holder.show(state, trips, places, recenter, picked) }, modifier = modifier) }
}

private class TripsHolder(
    context: Context, private val embedded: Boolean, dark: Boolean, loading: Int, loadingLine: Int, private val modes: ModeColors, ink: Int, ground: Int, accent: Int, onAccent: Int,
    private val onPick: (String?) -> Unit, private val onExpand: () -> Unit,
) {
    val map: MapView = OsmSetup.newMap(context, dark, loading, loadingLine)
    val frame = (if (embedded) TwoFingerFrame(context) { state?.touched = true } else TouchOwningFrame(context) { state?.touched = true }).apply {
        addView(map, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }
    private val density = context.resources.displayMetrics.density
    private val marks = Marks(ink, ground, accent, onAccent, density)
    private var lines = emptyList<Pair<Polyline, DrawnLine>>()
    private var shown: DrawnTrips? = null
    private var shownPlaces: List<DrawnPlace>? = null
    private var shownRecenter = 0
    private var laidOut = false
    var state: MapState? = null
        private set
    private var picked: String? = null

    init {
        map.addOnFirstLayoutListener { _, _, _, _, _ -> laidOut = true; place() }
    }

    fun show(at: MapState, trips: DrawnTrips, places: List<DrawnPlace>, recenter: Int, pick: String?) {
        val other = at !== state
        if (other) { state?.release(map); state = at; at.watch(map) }
        val refit = other || trips != shown || (trips.frame.isEmpty() && places != shownPlaces)
        if (trips != shown) {
            map.overlays.clear()
            // The most travelled on top.
            lines = trips.lines.asReversed().map { l ->
                Polyline(map).apply {
                    setPoints(l.points)
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                    infoWindow = null
                    setOnClickListener { _, _, _ -> false }
                } to l
            }
            map.overlays += lines.map { it.first }
            map.overlays += marks
        }
        picked = pick
        // The line touched stands out and the rest step back.
        val one = pick != null && lines.any { key(it.second) == pick }
        for ((p, l) in lines) {
            val it = key(l) == pick
            p.outlinePaint.color = modes.of(l.mode).copy(alpha = if (it) 1f else if (one) 0.3f else 0.8f).toArgb()
            p.outlinePaint.strokeWidth = (widthDp(l.count) + if (it) 3f else 0f) * density
        }
        shown = trips
        shownPlaces = places
        marks.places = places
        if (recenter != shownRecenter) { shownRecenter = recenter; state?.forget(); fit(animated = true) } else if (refit) place()
        map.invalidate()
    }

    private fun key(l: DrawnLine) = "l:" + l.source.trip.id

    /** Where the user left it, or framed on what it shows. */
    private fun place() { if (laidOut && state?.restore(map) != true) fit(animated = false) }

    private fun fit(animated: Boolean) {
        if (!laidOut) return
        val pts = shown?.frame.orEmpty().ifEmpty { shownPlaces.orEmpty().map { it.at } }
        if (pts.isEmpty()) return
        map.zoomToBoundingBox(BoundingBox.fromGeoPointsSafe(pts).increaseByScale(1.1f), animated, (56 * density).toInt(), 17.0, null)
    }

    /** Dots and names of the places over the lines, and the taps of both. */
    private inner class Marks(ink: Int, ground: Int, accent: Int, onAccent: Int, private val density: Float) : Overlay() {
        var places: List<DrawnPlace> = emptyList()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.STROKE; strokeWidth = 2 * density }
        private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ground; style = Paint.Style.FILL }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, map.context.resources.displayMetrics); isFakeBoldText = true }
        private val halo = Paint(text).apply { color = ground; style = Paint.Style.STROKE; strokeWidth = 4 * density; strokeJoin = Paint.Join.ROUND }
        private val accentFill = Paint(fill).apply { color = accent }
        private val currentText = Paint(text).apply { color = onAccent; textSize = text.textSize * 15 / 13 }
        private val p = Point()

        override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
            if (shadow) return
            val taken = ArrayList<RectF>()
            val current = places.firstOrNull { it.current }
            // Its label takes the room first; it is drawn last, over the rest.
            val pill = current?.let { pillOf(it, map) }?.also { taken += it }
            for (pl in places.sortedWith(FIRST)) {
                if (pl.current) continue
                map.projection.toPixels(pl.at, p)
                val x = p.x.toFloat(); val y = p.y.toFloat()
                c.drawCircle(x, y, 8 * density, base)
                if (pl.strong) c.drawCircle(x, y, 6 * density, fill) else c.drawCircle(x, y, 5 * density, ring)
                val name = shortName(pl.name)
                // To the right of its dot, or to the left where the map's buttons or edge would cover it.
                val wide = text.measureText(name)
                val left = if (x + 11 * density + wide <= map.width - 64 * density) x + 11 * density else x - 11 * density - wide
                val box = RectF(left, y - 10 * density, left + wide, y + 8 * density)
                if (taken.any { RectF.intersects(it, box) }) continue
                taken += box
                c.drawText(name, left, y + 5 * density, halo)
                c.drawText(name, left, y + 5 * density, text)
            }
            if (current == null || pill == null) return
            map.projection.toPixels(current.at, p)
            c.drawCircle(p.x.toFloat(), p.y.toFloat(), 11 * density, fill)
            c.drawCircle(p.x.toFloat(), p.y.toFloat(), 8 * density, accentFill)
            c.drawRoundRect(pill, 8 * density, 8 * density, accentFill)
            c.drawText(shortName(current.name), pill.left + 8 * density, pill.centerY() - (currentText.ascent() + currentText.descent()) / 2, currentText)
        }

        /** Beside the dot, on the side with room, as the other labels. */
        private fun pillOf(pl: DrawnPlace, map: MapView): RectF {
            map.projection.toPixels(pl.at, p)
            val wide = currentText.measureText(shortName(pl.name)) + 16 * density
            val half = (currentText.descent() - currentText.ascent()) / 2 + 4 * density
            val right = p.x + 15 * density
            val left = if (right + wide <= map.width - 64 * density) right else p.x - 15 * density - wide
            return RectF(left, p.y - half, left + wide, p.y + half)
        }

        /** In a page the whole map is one target; what is on it is touched full screen. */
        override fun onSingleTapUp(e: MotionEvent, map: MapView): Boolean = embedded.also { if (it) onExpand() }

        override fun onSingleTapConfirmed(e: MotionEvent, map: MapView): Boolean {
            if (embedded) return false
            val near = places.map { pl -> map.projection.toPixels(pl.at, p); pl to kotlin.math.hypot(p.x - e.x, p.y - e.y) }.minByOrNull { it.second }
            if (near != null && near.second <= 28 * density) { onPick("p:" + near.first.id); return true }
            val at = map.projection.fromPixels(e.x.toInt(), e.y.toInt()) as GeoPoint
            // Lines over one another: each tap takes the next one down. Away from all: none.
            val hits = lines.asReversed().filter { it.first.isCloseTo(at, 16.0 * density, map) }.map { key(it.second) }
            onPick(if (hits.isEmpty()) null else hits[(hits.indexOf(picked) + 1) % hits.size])
            return true
        }
    }
}
