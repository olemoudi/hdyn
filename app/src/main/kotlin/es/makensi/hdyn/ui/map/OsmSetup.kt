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
import org.osmdroid.views.MapView
import java.io.File

/**
 * One OpenStreetMap view the way HDYN wants it everywhere (place picker, trip track): tiles cached in the
 * app's own cache dir and capped, a generic User-Agent, multi-touch, and inverted desaturated tiles on the
 * dark scheme. Only created once the user opted in to map tiles.
 */
object OsmSetup {
    fun newMap(context: Context, dark: Boolean, loadingColor: Int, loadingLineColor: Int): MapView {
        Configuration.getInstance().apply {
            userAgentValue = Http.USER_AGENT
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
            // osmdroid's default keeps up to ~600 MB of tiles; HDYN needs a few MB.
            tileFileSystemCacheMaxBytes = 40L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 30L * 1024 * 1024
        }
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

/** Keeps a scrolling parent (a list) from taking the map's drags: pan and pinch stay on the map. */
class TouchOwningFrame(context: Context) : FrameLayout(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(event)
    }
}
