package es.makensi.hdyn.core.roads

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Mode
import kotlin.math.floor

/** Which streets a tile brings. */
enum class Net(val code: String, val deg: Double) {
    /** Every street open to cars, ~5 km tiles. */
    DRIVE("d", 0.05),
    /** Streets, paths, footways and stairs, ~5 km tiles (walking and cycling). */
    WALK("w", 0.05),
    /** Only main roads, ~25 km tiles: the middle of a long drive. */
    MAJOR("m", 0.25),
}

/**
 * A square of OpenStreetMap's road network on a fixed grid. Its corners are all a request says: which
 * streets inside it matter, and between which points, never leaves the phone.
 */
data class RoadTile(val net: Net, val row: Int, val col: Int) {
    val key: String get() = "${net.code}_${row}_$col"

    fun query(): String {
        fun c(v: Int) = "%.2f".format(java.util.Locale.ROOT, v * net.deg)
        val bb = "${c(row)},${c(col)},${c(row + 1)},${c(col + 1)}"
        val ways = when (net) {
            Net.DRIVE -> """way["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street)(_link)?$"]($bb)"""
            Net.MAJOR -> """way["highway"~"^(motorway|trunk|primary|secondary|tertiary)(_link)?$"]($bb)"""
            Net.WALK -> """way["highway"~"^(trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|pedestrian|footway|path|steps|cycleway|track)(_link)?$"]($bb)"""
        }
        val turns = if (net == Net.WALK) "" else """rel(bw.w)["type"="restriction"];out body qt;"""
        return """[out:json][timeout:60];$ways->.w;.w out body qt;node(w.w);out body qt;$turns"""
    }

    companion object {
        fun at(net: Net, lat: Double, lon: Double) = RoadTile(net, floor(lat / net.deg).toInt(), floor(lon / net.deg).toInt())
    }
}

object RoadPlan {
    const val MAX_TILES = 36
    /** Up to here a drive is looked at with every street; beyond, only around its two ends. */
    const val FULL_DRIVE_M = 12_000.0
    const val END_RADIUS_M = 2_500.0
    private val MAX_M = mapOf(Mode.WALK to 8_000.0, Mode.BIKE to 20_000.0, Mode.CAR to 90_000.0)

    /** The tiles needed to look for other ways between a track's two ends; null when it is too far to be worth it. */
    fun tiles(mode: Mode, track: List<TrackPoint>): Set<RoadTile>? {
        if (track.size < 2) return null
        val a = track.first(); val b = track.last()
        val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
        if (d > (MAX_M[mode] ?: return null)) return null
        val out = LinkedHashSet<RoadTile>()
        fun ellipse(net: Net, slack: Double) {
            // Every way no longer than the slack allows stays inside this ellipse.
            val reach = d * 1.25 + slack
            val pad = (reach / 111_000.0)
            val step = net.deg / 5
            val lonPad = pad / kotlin.math.cos(Math.toRadians(a.lat)).coerceAtLeast(0.1)
            var lat = minOf(a.lat, b.lat) - pad
            while (lat <= maxOf(a.lat, b.lat) + pad) {
                var lon = minOf(a.lon, b.lon) - lonPad
                while (lon <= maxOf(a.lon, b.lon) + lonPad) {
                    if (Geo.distanceM(lat, lon, a.lat, a.lon) + Geo.distanceM(lat, lon, b.lat, b.lon) <= reach) out += RoadTile.at(net, lat, lon)
                    lon += step
                }
                lat += step
            }
        }
        when {
            mode != Mode.CAR -> ellipse(Net.WALK, 600.0)
            d <= FULL_DRIVE_M -> ellipse(Net.DRIVE, 1_500.0)
            else -> {
                ellipse(Net.MAJOR, 4_000.0)
                for (p in listOf(a, b)) {
                    val dLat = END_RADIUS_M / 111_000.0
                    val dLon = dLat / kotlin.math.cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
                    for (i in -1..1) for (j in -1..1) out += RoadTile.at(Net.DRIVE, p.lat + i * dLat, p.lon + j * dLon)
                }
            }
        }
        // The way actually taken must be on the map too, or it could not be measured on it.
        val own = if (mode == Mode.CAR) (if (d <= FULL_DRIVE_M) Net.DRIVE else Net.MAJOR) else Net.WALK
        for (p in Corridor.resample(track, 200.0)) out += RoadTile.at(own, p.lat, p.lon)
        return out.takeIf { it.size <= MAX_TILES }
    }
}
