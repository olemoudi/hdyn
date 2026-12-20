package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import kotlin.math.ceil

/** Which way a trip went, as the set of ~250 m cells its track crosses. */
object Paths {
    const val CELL_M = 250.0
    private const val SAMPLE_M = 80.0
    /** Two trips sharing this much of their cells went the same way. */
    const val SAME_WAY = 0.45

    fun cells(trip: Trip): Set<Long> {
        val pts = TrackCodec.decode(trip.track)
        val out = HashSet<Long>()
        if (pts.isEmpty()) return out
        out += Geo.cell(pts[0].lat, pts[0].lon, CELL_M)
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
            val n = ceil(d / SAMPLE_M).toInt().coerceIn(1, 2_000)
            for (k in 1..n) {
                val f = k.toDouble() / n
                out += Geo.cell(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f, CELL_M)
            }
        }
        return out
    }

    fun jaccard(a: Set<Long>, b: Set<Long>): Double {
        // No track is no evidence (an old trip compacted to its times): never "the same way".
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        return inter.toDouble() / (a.size + b.size - inter)
    }

    /** Modes that can share a variant: a bus and a car on the same streets are different ways. */
    fun family(m: Mode): Mode = when (m) {
        Mode.VEHICLE -> Mode.CAR
        Mode.WAIT -> Mode.WALK
        else -> m
    }
}
