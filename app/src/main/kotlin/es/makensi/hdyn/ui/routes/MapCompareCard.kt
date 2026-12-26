package es.makensi.hdyn.ui.routes

import android.graphics.Paint
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.roads.MapAdvice
import es.makensi.hdyn.core.roads.MapCheck
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.deltaText
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.variantName
import es.makensi.hdyn.ui.map.OsmSetup
import es.makensi.hdyn.ui.map.TouchOwningFrame
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Spacing
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Polyline

/** What the map says about this route: a way not tried yet, that the usual one is fine, or an offer to look. */
@Composable
fun MapCompareCard(route: Route, advice: MapAdvice?, trying: Boolean) {
    // Nothing a road map can judge (public transport only).
    if (route.variants.none { it.mode == Mode.CAR || it.mode == Mode.BIKE || it.mode == Mode.WALK }) return
    val c = LocalContext.current.container
    val settings by c.settings.flow.collectAsState()
    val checks by c.roads.flow.collectAsState()
    var ask by remember { mutableStateOf(false) }
    if (ask) CompareConsent(onDismiss = { ask = false })
    HCard {
        Text(stringResource(R.string.mapcmp_title), style = MaterialTheme.typography.titleMedium)
        val check = checks.firstOrNull { it.routeKey == route.key }
        val p = advice?.best
        when {
            !settings.compareWithMap -> {
                Note(stringResource(R.string.mapcmp_offer))
                TextButton(onClick = { ask = true }) { Text(stringResource(R.string.mapcmp_turn_on)) }
            }
            check == null -> Note(stringResource(R.string.mapcmp_waiting))
            check.status == MapCheck.Status.TOO_FAR -> Note(stringResource(R.string.mapcmp_too_far))
            advice == null -> Note(stringResource(R.string.mapcmp_no_match))
            p == null -> Text(stringResource(R.string.mapcmp_agrees, variantName(advice.own)), style = MaterialTheme.typography.bodyLarge)
            else -> {
                Text(
                    if (p.byDistance) stringResource(R.string.mapcmp_shorter, distance(p.savedM), distance(p.way.meters), distance(check.ownM))
                    else stringResource(R.string.mapcmp_faster, deltaText(p.savedS), distance(p.way.meters), distance(check.ownM)),
                    style = MaterialTheme.typography.bodyLarge,
                )
                val own = Hdyn.modes.of(advice.own.mode)
                val new = MaterialTheme.colorScheme.secondary
                val ownLine = remember(check.ownTrack) { TrackCodec.decode(check.ownTrack) }
                val newLine = remember(p.way.track) { TrackCodec.decode(p.way.track) }
                if (settings.mapTiles) TwoWaysMap(ownLine, newLine, own, new) else TwoWaysDrawing(ownLine, newLine, own, new)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.l)) {
                    Key(own, variantName(advice.own)); Key(new, stringResource(R.string.mapcmp_key_new))
                }
                Note(stringResource(if (advice.own.mode == Mode.WALK) R.string.mapcmp_caveat_walk else R.string.mapcmp_caveat))
                TryButton(route, trying, advice.own.mode, track = p.way.track)
            }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Key(color: Color, text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
    Text(text, style = MaterialTheme.typography.labelSmall)
}

/** Says exactly what leaves the phone and when, before anything does. */
@Composable
fun CompareConsent(onDismiss: () -> Unit) {
    val c = LocalContext.current.container
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mapcmp_title)) },
        text = { Text(stringResource(R.string.mapcmp_consent)) },
        confirmButton = { TextButton(onClick = { c.edit("compare with map on") { setCompareWithMap(true) }; onDismiss() }) { Text(stringResource(R.string.mapcmp_turn_on)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Both ways without a map (map images not allowed): the shape is enough to recognise them. */
@Composable
private fun TwoWaysDrawing(own: List<TrackPoint>, new: List<TrackPoint>, ownColor: Color, newColor: Color) {
    Canvas(Modifier.fillMaxWidth().height(Spacing.trackHeight)) {
        val o = own.firstOrNull() ?: return@Canvas
        fun xy(l: List<TrackPoint>) = l.map { Geo.toXY(it.lat, it.lon, o.lat, o.lon) }
        val a = xy(own); val b = xy(new); val all = a + b
        val minX = all.minOf { it.first }; val maxX = all.maxOf { it.first }
        val minY = all.minOf { it.second }; val maxY = all.maxOf { it.second }
        val pad = 16.dp.toPx()
        val k = minOf((size.width - 2 * pad) / (maxX - minX).coerceAtLeast(1.0), (size.height - 2 * pad) / (maxY - minY).coerceAtLeast(1.0))
        val offX = (size.width - (maxX - minX) * k) / 2; val offY = (size.height - (maxY - minY) * k) / 2
        fun at(p: Pair<Double, Double>) = Offset((offX + (p.first - minX) * k).toFloat(), (size.height - offY - (p.second - minY) * k).toFloat())
        fun draw(l: List<Pair<Double, Double>>, color: Color, w: Float) = l.zipWithNext { p, q -> drawLine(color, at(p), at(q), w, StrokeCap.Round) }
        draw(a, ownColor, 6.dp.toPx()); draw(b, newColor, 3.dp.toPx())
    }
}

@Composable
private fun TwoWaysMap(own: List<TrackPoint>, new: List<TrackPoint>, ownColor: Color, newColor: Color) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val frame = remember(own, new, dark) {
        val density = ctx.resources.displayMetrics.density
        val map = OsmSetup.newMap(ctx, dark, scheme.surfaceContainerHigh.toArgb(), scheme.outlineVariant.toArgb())
        fun line(l: List<TrackPoint>, color: Color, dp: Float) = Polyline(map).apply {
            setPoints(l.map { GeoPoint(it.lat, it.lon) })
            outlinePaint.color = color.toArgb(); outlinePaint.strokeWidth = dp * density
            outlinePaint.strokeCap = Paint.Cap.ROUND; outlinePaint.strokeJoin = Paint.Join.ROUND
            setOnClickListener { _, _, _ -> false }
            infoWindow = null
        }
        map.overlays += line(own, ownColor, 7f)
        map.overlays += line(new, newColor, 4f)
        val box = BoundingBox.fromGeoPointsSafe((own + new).map { GeoPoint(it.lat, it.lon) })
        map.addOnFirstLayoutListener { _, _, _, _, _ -> map.zoomToBoundingBox(box.increaseByScale(1.15f), false, (32 * density).toInt(), 17.0, null) }
        TouchOwningFrame(ctx).apply { addView(map, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) } to map
    }
    DisposableEffect(frame) { frame.second.onResume(); onDispose { frame.second.onPause(); frame.second.onDetach() } }
    Box(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(12.dp)).clipToBounds()) {
        AndroidView(factory = { frame.first }, modifier = Modifier.matchParentSize())
        Text(
            stringResource(R.string.map_attribution), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}
