package es.makensi.hdyn.data

import es.makensi.hdyn.core.geo.GeoLinks
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.net.ShortLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** A point handed to HDYN (shared from a map app, opened as `geo:`, or pasted), on its way to a new anchor. */
sealed interface SharedPoint {
    data object Resolving : SharedPoint
    data class Found(val lat: Double, val lon: Double, val label: String?) : SharedPoint
    /** [unreachable]: a short link could not be followed (offline), rather than led nowhere. */
    data class Failed(val unreachable: Boolean) : SharedPoint
    /** Open an existing place's dialog (a suggestion's "save it", the place screen's "edit"). */
    data class EditPlace(val id: String) : SharedPoint
}

class SharedPoints(private val scope: CoroutineScope) {
    private val _flow = MutableStateFlow<SharedPoint?>(null)
    /** Non-null while the Places screen has something to show; it calls [consume] when it took it. */
    val flow: StateFlow<SharedPoint?> = _flow

    /** [source] for the log only: "share", "view" or "paste". Logs kinds, never the text or the point. */
    fun accept(text: String?, source: String) {
        when (val p = GeoLinks.parse(text)) {
            is GeoLinks.Point -> {
                DiagLog.i("Places", "point received via $source")
                _flow.value = SharedPoint.Found(p.lat, p.lon, p.label)
            }
            is GeoLinks.ShortLink -> {
                DiagLog.i("Places", "short link received via $source, resolving")
                _flow.value = SharedPoint.Resolving
                scope.launch {
                    _flow.value = when (val r = ShortLinks.resolve(p.url)) {
                        is ShortLinks.Outcome.Found -> SharedPoint.Found(r.point.lat, r.point.lon, p.label)
                        ShortLinks.Outcome.NoCoordinates -> SharedPoint.Failed(unreachable = false)
                        ShortLinks.Outcome.Unreachable -> SharedPoint.Failed(unreachable = true)
                    }
                }
            }
            GeoLinks.Nothing -> {
                DiagLog.i("Places", "nothing that is a point received via $source")
                _flow.value = SharedPoint.Failed(unreachable = false)
            }
        }
    }

    /** A spot suggested by HDYN, on its way to a new anchor (no network, no parsing). */
    fun newAt(lat: Double, lon: Double) { _flow.value = SharedPoint.Found(lat, lon, null) }

    fun editPlace(id: String) { _flow.value = SharedPoint.EditPlace(id) }

    fun consume() { _flow.value = null }
}
