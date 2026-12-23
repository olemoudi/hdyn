package es.makensi.hdyn.core.roads

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackPoint
import kotlin.math.ceil

/** The strip of ground within [radiusM] of a line; answers "is this point on it?" in constant time. */
class Corridor(line: List<TrackPoint>, private val radiusM: Double) {
    private val lat0 = line.firstOrNull()?.lat ?: 0.0
    private val lon0 = line.firstOrNull()?.lon ?: 0.0
    private val cells = HashMap<Long, MutableList<Pair<Double, Double>>>()

    init {
        for (p in resample(line, radiusM / 3)) {
            val xy = Geo.toXY(p.lat, p.lon, lat0, lon0)
            cells.getOrPut(key(cell(xy.first), cell(xy.second))) { ArrayList(4) } += xy
        }
    }

    private fun cell(v: Double) = Math.floor(v / radiusM).toInt()
    private fun key(x: Int, y: Int) = (x.toLong() shl 32) xor (y.toLong() and 0xffffffffL)

    fun contains(lat: Double, lon: Double): Boolean {
        val (x, y) = Geo.toXY(lat, lon, lat0, lon0)
        val cx = cell(x); val cy = cell(y)
        for (i in -1..1) for (j in -1..1) {
            for (p in cells[key(cx + i, cy + j)] ?: continue) {
                val dx = p.first - x; val dy = p.second - y
                if (dx * dx + dy * dy <= radiusM * radiusM) return true
            }
        }
        return false
    }

    /** How much of [line] lies on this strip, 0–1. */
    fun share(line: List<TrackPoint>): Double {
        val pts = resample(line, 25.0)
        return if (pts.isEmpty()) 0.0 else pts.count { contains(it.lat, it.lon) }.toDouble() / pts.size
    }

    companion object {
        fun resample(line: List<TrackPoint>, everyM: Double): List<TrackPoint> {
            if (line.size < 2) return line
            val out = ArrayList<TrackPoint>()
            out += line[0]
            for (i in 1 until line.size) {
                val a = line[i - 1]; val b = line[i]
                val n = ceil(Geo.distanceM(a.lat, a.lon, b.lat, b.lon) / everyM).toInt().coerceIn(1, 5_000)
                for (k in 1..n) {
                    val f = k.toDouble() / n
                    out += TrackPoint(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f, b.tS)
                }
            }
            return out
        }
    }
}
