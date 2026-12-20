package es.makensi.hdyn.ui.places

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Point
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import es.makensi.hdyn.R
import es.makensi.hdyn.net.Http
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import java.io.File
import kotlin.math.cos
import kotlin.math.ln

/** A place already known, drawn faintly so the new one can be placed against it. */
data class MapPlace(val lat: Double, val lon: Double, val radiusM: Int, val anchor: Boolean)

/**
 * OpenStreetMap tiles with one pin and its radius (after rwilco's `OsmMap`). A tap or long-press
 * moves the pin. Tiles are cached in the app's own cache dir (osmdroid's default is external
 * storage) and inverted on the dark scheme. Offline the map stays blank but the pin still works.
 * Only composed once the user opted in to map tiles ([es.makensi.hdyn.data.Settings.mapTiles]).
 */
@Composable
fun OsmMap(
    pin: GeoPoint?,
    radiusM: Int,
    onPick: (GeoPoint) -> Unit,
    heightDp: Float,
    modifier: Modifier = Modifier,
    here: GeoPoint? = null,
    others: List<MapPlace> = emptyList(),
    /** Bumped to fly to [here] (the "my location" button). */
    recenter: Int = 0,
    /** Bumped to fly to [pin] (a search result chosen). */
    flyToPin: Int = 0,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    val lifecycleOwner = LocalLifecycleOwner.current
    val holder = remember {
        MapHolder(
            context, dark,
            loadingColor = scheme.surfaceContainerHigh.toArgb(), loadingLineColor = scheme.outlineVariant.toArgb(),
            pinColor = scheme.primary.toArgb(), otherColor = scheme.onSurfaceVariant.toArgb(),
            hereColor = HERE_BLUE, hereRimColor = scheme.surfaceContainerLowest.toArgb(), onPick = onPick,
        )
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> holder.map.onResume()
                Lifecycle.Event.ON_PAUSE -> holder.map.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            holder.map.onDetach()
        }
    }
    AndroidView(
        factory = { holder.map },
        update = { holder.show(pin, here, radiusM, others, recenter, flyToPin, heightDp) },
        modifier = modifier,
    )
}

private class MapHolder(
    context: Context,
    dark: Boolean,
    loadingColor: Int,
    loadingLineColor: Int,
    private val pinColor: Int,
    private val otherColor: Int,
    hereColor: Int,
    hereRimColor: Int,
    onPick: (GeoPoint) -> Unit,
) {
    val map: MapView
    private val marker: Marker
    private val circle: Polygon
    private val here: HereOverlay
    private val otherCircles = mutableListOf<Polygon>()
    private var shownPin: GeoPoint? = null
    private var shownOthers: List<MapPlace>? = null
    private var shownRecenter = 0
    private var shownFly = 0
    private var placedCamera = false

    init {
        Configuration.getInstance().apply {
            // Generic, like every other request HDYN makes: no device or account in it.
            userAgentValue = Http.USER_AGENT
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
            // osmdroid's default keeps up to ~600 MB of tiles; a picker opened now and then needs a few MB.
            tileFileSystemCacheMaxBytes = 40L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 30L * 1024 * 1024
        }
        map = MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
            controller.setZoom(5.0)
            controller.setCenter(GeoPoint(40.0, -3.7))
            overlayManager.tilesOverlay.setLoadingBackgroundColor(if (dark) inverted(loadingColor) else loadingColor)
            overlayManager.tilesOverlay.setLoadingLineColor(if (dark) inverted(loadingLineColor) else loadingLineColor)
            if (dark) {
                // Inverted and desaturated: a bright beige map on the dark scheme is a torch in a dark room.
                val m = ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
                m.postConcat(ColorMatrix().apply { setSaturation(0.2f) })
                overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(m))
            }
        }
        val icon = ContextCompat.getDrawable(context, R.drawable.ic_map_pin)!!.mutate()
        DrawableCompat.setTint(icon, pinColor)
        marker = Marker(map).apply {
            this.icon = icon
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            setInfoWindow(null)
            setOnMarkerClickListener { _, _ -> true }
        }
        circle = Polygon(map).apply {
            fillPaint.color = (pinColor and 0x00FFFFFF) or (0x2E shl 24)
            outlinePaint.color = pinColor
            outlinePaint.strokeWidth = 3f
            setInfoWindow(null)
        }
        map.overlays.add(
            MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint): Boolean { onPick(p); return true }
                override fun longPressHelper(p: GeoPoint): Boolean { onPick(p); return true }
            }),
        )
        here = HereOverlay(hereColor, hereRimColor, context.resources.displayMetrics.density)
        map.overlays.add(here)
    }

    fun show(pin: GeoPoint?, hereAt: GeoPoint?, radiusM: Int, others: List<MapPlace>, recenter: Int, flyToPin: Int, heightDp: Float) {
        here.position = hereAt
        if (others != shownOthers) {
            shownOthers = others
            map.overlays.removeAll(otherCircles.toSet())
            otherCircles.clear()
            others.forEach { o ->
                val color = if (o.anchor) pinColor else otherColor
                otherCircles += Polygon(map).apply {
                    points = Polygon.pointsAsCircle(GeoPoint(o.lat, o.lon), o.radiusM.toDouble())
                    fillPaint.color = (color and 0x00FFFFFF) or (0x14 shl 24)
                    outlinePaint.color = (color and 0x00FFFFFF) or (0x80 shl 24)
                    outlinePaint.strokeWidth = 2f
                    setInfoWindow(null)
                    setOnClickListener { _, _, _ -> false }
                }
            }
            // Under the pin and the dot: index 1 is just above the tap receiver.
            map.overlays.addAll(1, otherCircles)
        }
        if (pin == null) {
            map.overlays.remove(marker)
            map.overlays.remove(circle)
        } else {
            marker.position = pin
            circle.points = Polygon.pointsAsCircle(pin, radiusM.toDouble())
            if (circle !in map.overlays) map.overlays.add(circle)
            if (marker !in map.overlays) map.overlays.add(marker)
        }
        when {
            flyToPin != shownFly && pin != null -> {
                shownFly = flyToPin
                map.controller.setZoom(zoomFittingCircle(maxOf(radiusM, OPENING_RADIUS_M), pin.latitude, heightDp))
                map.controller.animateTo(pin)
                placedCamera = true
            }
            recenter != shownRecenter && hereAt != null -> {
                shownRecenter = recenter
                map.controller.setZoom(16.0)
                map.controller.animateTo(hereAt)
                placedCamera = true
            }
            // The first pin (an existing place, a shared point) frames its circle; a tapped pin does not
            // move the camera, so a person panning around is never yanked.
            pin != null && shownPin == null && !placedCamera -> {
                map.controller.setZoom(zoomFittingCircle(maxOf(radiusM, OPENING_RADIUS_M), pin.latitude, heightDp))
                map.controller.setCenter(pin)
                placedCamera = true
            }
            pin == null && hereAt != null && !placedCamera -> {
                map.controller.setZoom(15.0)
                map.controller.setCenter(hereAt)
                placedCamera = true
            }
        }
        shownPin = pin
        map.invalidate()
    }

    private fun inverted(argb: Int): Int = (argb and 0xFF000000.toInt()) or (argb.inv() and 0x00FFFFFF)
}

/** The blue dot: where the phone is. Static: a picker is open for seconds, a pulse would buy nothing. */
private class HereOverlay(dotColor: Int, rimColor: Int, private val density: Float) : Overlay() {
    var position: GeoPoint? = null
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor; style = Paint.Style.FILL }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor; alpha = 50; style = Paint.Style.FILL }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = rimColor; style = Paint.Style.STROKE; strokeWidth = 2f * density }
    private val at = Point()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val where = position ?: return
        mapView.projection.toPixels(where, at)
        val x = at.x.toFloat()
        val y = at.y.toFloat()
        canvas.drawCircle(x, y, 14f * density, halo)
        canvas.drawCircle(x, y, 5f * density, dot)
        canvas.drawCircle(x, y, 5f * density, rim)
    }
}

/** The whole world's colour for "you" on a map; nothing else in HDYN is this blue. */
private const val HERE_BLUE = 0xFF4285F4.toInt()
private const val OPENING_RADIUS_M = 300
private const val CIRCLE_MARGIN = 1.15
/** Metres per dp at zoom 0; tiles are scaled to density, so one tile is 256 dp everywhere. */
private const val METRES_PER_DP_AT_ZOOM_0 = 156543.03392

/** The zoom at which a circle of [radiusM] fits a map [heightDp] tall (rwilco's `zoomFittingCircle`). */
internal fun zoomFittingCircle(radiusM: Int, latitude: Double, heightDp: Float): Double {
    val metresPerDp = METRES_PER_DP_AT_ZOOM_0 * cos(Math.toRadians(latitude)).coerceAtLeast(0.01)
    val wanted = 2.0 * radiusM * CIRCLE_MARGIN
    return (ln(heightDp * metresPerDp / wanted) / ln(2.0)).coerceIn(3.0, 19.0)
}
