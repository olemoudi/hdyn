package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Knowledge
import java.time.Instant
import java.time.ZoneId

/** A spot the user keeps stopping at briefly (an errand on the way), not yet a place. */
data class Spot(val lat: Double, val lon: Double, val days: Int, val visits: Int, val medianStayS: Int, val lastAt: Long) {
    /** Stable while the spot stays put (~150 m cells), for dismissing. */
    val key: String get() = "spot:" + Geo.cell(lat, lon, 150.0)
}

/**
 * Frequent short visits: the stops merged into trips ([es.makensi.hdyn.core.model.Stop]) that were reached on
 * foot, clustered within [RADIUS_M], on at least [MIN_DAYS] different days of the last [WINDOW_DAYS]. Spots of
 * passage (vehicle on both sides: jams, lights, platforms) never count, and nothing near an existing place —
 * including one the user said is not a place.
 */
object Spots {
    const val WINDOW_DAYS = 42
    const val MIN_DAYS = 4
    const val RADIUS_M = 100.0

    private class Cluster(var lat: Double, var lon: Double) {
        val at = ArrayList<Long>()
        val stays = ArrayList<Int>()
    }

    fun frequent(k: Knowledge, zone: ZoneId, now: Long): List<Spot> {
        val since = now - WINDOW_DAYS * 86_400_000L
        val stops = k.trips.asSequence().filter { it.end >= since }
            .flatMap { t -> t.stops.asSequence().filter { it.visit }.map { s -> Triple(s, t.start + s.atS * 1000L, s.durationS) } }
            .filter { it.second >= since }
            .sortedBy { it.second }
            .toList()
        val clusters = ArrayList<Cluster>()
        for ((s, at, dur) in stops) {
            val c = clusters.firstOrNull { Geo.distanceM(it.lat, it.lon, s.lat, s.lon) <= RADIUS_M }
                ?: Cluster(s.lat, s.lon).also { clusters += it }
            val n = c.at.size + 1
            c.lat += (s.lat - c.lat) / n
            c.lon += (s.lon - c.lon) / n
            c.at += at
            c.stays += dur
        }
        return clusters.mapNotNull { c ->
            val days = c.at.map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.distinct().size
            if (days < MIN_DAYS) return@mapNotNull null
            if (k.places.any { Geo.distanceM(it.lat, it.lon, c.lat, c.lon) <= it.radiusM + RADIUS_M / 2 }) return@mapNotNull null
            Spot(c.lat, c.lon, days, c.at.size, c.stays.sorted()[c.stays.size / 2], c.at.max())
        }.sortedByDescending { it.days }
    }
}
