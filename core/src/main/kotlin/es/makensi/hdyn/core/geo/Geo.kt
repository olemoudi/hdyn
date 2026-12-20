package es.makensi.hdyn.core.geo

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val EARTH_M = 6_371_008.8

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = (lat2 - lat1) * PI / 180
        val dLon = (lon2 - lon1) * PI / 180
        val a = sin(dLat / 2).let { it * it } +
            cos(lat1 * PI / 180) * cos(lat2 * PI / 180) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** Local equirectangular projection around [lat0] (metres); good enough within a few km. */
    fun toXY(lat: Double, lon: Double, lat0: Double, lon0: Double): Pair<Double, Double> {
        val x = (lon - lon0) * PI / 180 * EARTH_M * cos(lat0 * PI / 180)
        val y = (lat - lat0) * PI / 180 * EARTH_M
        return x to y
    }

    /** Distance from point P to segment AB, metres (local projection). */
    fun distanceToSegmentM(
        pLat: Double, pLon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double,
    ): Double {
        val (px, py) = toXY(pLat, pLon, aLat, aLon)
        val (bx, by) = toXY(bLat, bLon, aLat, aLon)
        val len2 = bx * bx + by * by
        if (len2 == 0.0) return sqrt(px * px + py * py)
        val t = ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * A ~[sizeM] square cell id. Used for path signatures (which streets a trip went along)
     * and for coarse transit-stop tiles. Longitude cells are scaled at the cell's latitude band.
     */
    fun cell(lat: Double, lon: Double, sizeM: Double): Long {
        val latStep = sizeM / 111_320.0
        val row = floor(lat / latStep).toLong()
        val bandLat = (row + 0.5) * latStep
        val lonStep = sizeM / (111_320.0 * cos(bandLat * PI / 180).coerceAtLeast(0.01))
        val col = floor(lon / lonStep).toLong()
        return (row shl 32) xor (col and 0xffffffffL)
    }
}

/** A point of a simplified track: position and seconds since the trip's start. */
data class TrackPoint(val lat: Double, val lon: Double, val tS: Int)

/**
 * Google's polyline algorithm (1e5) extended with a third, time column in seconds:
 * a compact text form of a track (~6 bytes per point) that survives JSON untouched.
 */
object TrackCodec {
    fun encode(points: List<TrackPoint>): String {
        val sb = StringBuilder(points.size * 8)
        var pLat = 0L; var pLon = 0L; var pT = 0L
        for (p in points) {
            val lat = (p.lat * 1e5).roundToLong()
            val lon = (p.lon * 1e5).roundToLong()
            val t = p.tS.toLong()
            put(sb, lat - pLat); put(sb, lon - pLon); put(sb, t - pT)
            pLat = lat; pLon = lon; pT = t
        }
        return sb.toString()
    }

    fun decode(s: String): List<TrackPoint> {
        val out = ArrayList<TrackPoint>(s.length / 6)
        var i = 0
        var lat = 0L; var lon = 0L; var t = 0L
        fun next(): Long {
            var result = 0L; var shift = 0
            while (true) {
                val b = s[i++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            lat += next(); lon += next(); t += next()
            out += TrackPoint(lat / 1e5, lon / 1e5, t.toInt())
        }
        return out
    }

    private fun put(sb: StringBuilder, v: Long) {
        var x = if (v < 0) (v shl 1).inv() else v shl 1
        while (x >= 0x20) {
            sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar())
            x = x shr 5
        }
        sb.append((x + 63).toInt().toChar())
    }
}

object Simplify {
    /** Douglas–Peucker over positions; first and last points always kept. */
    fun douglasPeucker(points: List<TrackPoint>, epsilonM: Double): List<TrackPoint> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true; keep[points.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to points.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var maxD = 0.0; var idx = -1
            for (k in a + 1 until b) {
                val d = Geo.distanceToSegmentM(
                    points[k].lat, points[k].lon, points[a].lat, points[a].lon, points[b].lat, points[b].lon,
                )
                if (d > maxD) { maxD = d; idx = k }
            }
            if (idx >= 0 && maxD > epsilonM) {
                keep[idx] = true
                stack.addLast(a to idx); stack.addLast(idx to b)
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }
}
