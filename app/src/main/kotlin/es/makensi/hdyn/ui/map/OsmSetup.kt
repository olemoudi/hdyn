package es.makensi.hdyn.ui.map

import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.view.MotionEvent
import android.widget.FrameLayout
import es.makensi.hdyn.net.Http
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.views.MapView
import java.io.File

/**
 * One OpenStreetMap view the way HDYN wants it everywhere (place picker, trip track): tiles cached in the
 * app's own cache dir and capped, a generic User-Agent, multi-touch, and inverted desaturated tiles on the
 * dark scheme. Only created once the user opted in to map tiles.
 */
object OsmSetup {
    /** Above this the cache starts afresh when the process does. */
    private const val CACHE_BYTES = 40L * 1024 * 1024
    private var checked = false

    fun cacheDir(context: Context) = File(context.cacheDir, "osmdroid")
    fun cacheBytes(context: Context): Long = cacheDir(context).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Deletes the map images. Their database stays open for the life of the process, so it is closed first. */
    fun clearCache(context: Context) {
        configure(context)
        runCatching { SqlTileWriter().refreshDb() }
        cacheDir(context).deleteRecursively()
        File(cacheDir(context), "tiles").mkdirs()
    }

    private fun configure(context: Context) {
        Configuration.getInstance().apply {
            userAgentValue = Http.USER_AGENT
            osmdroidBasePath = cacheDir(context)
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
            // osmdroid's default keeps up to ~600 MB. Its trimming deletes rows but never shrinks the file, so once at the
            // limit it would throw tiles away on every download: a last resort, with [CACHE_BYTES] below it.
            tileFileSystemCacheMaxBytes = CACHE_BYTES * 3 / 2
            tileFileSystemCacheTrimBytes = CACHE_BYTES
        }
        if (!checked) {
            checked = true // before the first map opens the database
            if (cacheBytes(context) > CACHE_BYTES) cacheDir(context).deleteRecursively()
            File(cacheDir(context), "tiles").mkdirs()
        }
    }

    fun newMap(context: Context, dark: Boolean, loadingColor: Int, loadingLineColor: Int): MapView {
        configure(context)
        return MapView(context).apply {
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
    }

    private fun inverted(argb: Int): Int = (argb and 0xFF000000.toInt()) or (argb.inv() and 0x00FFFFFF)
}

/**
 * A map inside a page: one finger scrolls the page and taps the map, two move and zoom it (as embedded maps do
 * everywhere). Otherwise a map as wide as the screen is a trap for whoever is just reading down.
 */
class TwoFingerFrame(context: Context, private val onMove: () -> Unit = {}) : FrameLayout(context) {
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var two = false

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; moved = false; two = false }
            MotionEvent.ACTION_POINTER_DOWN -> if (!two) { two = true; onMove(); parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_MOVE -> if (!two) {
                if (kotlin.math.hypot(event.x - downX, event.y - downY) > slop) moved = true
                return true // not for the map: the page may still take it as a scroll
            }
            MotionEvent.ACTION_UP -> if (moved && !two) {
                // A swipe the page did not want (sideways, or at its end) is not a tap either.
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                return super.dispatchTouchEvent(cancel).also { cancel.recycle() }
            }
        }
        return super.dispatchTouchEvent(event)
    }
}

/** Keeps a scrolling parent (a list) from taking the map's drags: pan and pinch stay on the map. */
class TouchOwningFrame(context: Context, private val onMove: () -> Unit = {}) : FrameLayout(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { onMove(); parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(event)
    }
}
