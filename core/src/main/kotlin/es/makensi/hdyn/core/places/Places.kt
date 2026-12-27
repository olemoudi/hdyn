package es.makensi.hdyn.core.places

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import java.time.Instant
import java.time.ZoneId

object Places {
    /** The smallest circle a place can have. */
    const val MIN_RADIUS_M = 80
    /** A learnt place catches stays this close to its centre. */
    const val AUTO_RADIUS_M = 120
    /** Visits before a learnt place counts as one of "your places" (shown, routes made to it). */
    const val FREQUENT_VISITS = 2
    private const val HOUR_OF_WEEK = 168
    internal const val HOUR_CAP_MIN = 60 * 500

    /** The place a position belongs to: inside its radius, nearest centre first; ignored ones never. */
    fun match(places: List<Place>, lat: Double, lon: Double): Place? =
        places.asSequence()
            .filter { !it.ignored }
            .map { it to Geo.distanceM(it.lat, it.lon, lat, lon) }
            .filter { (p, d) -> d <= p.radiusM }
            .minByOrNull { (p, d) -> d - if (p.anchor) 1_000 else 0 } // an anchor wins a tie with a learnt place
            ?.first

    /**
     * Two records of one place (the owner's rule, 2026-12-27): centres closer than the smallest circle there is. When
     * HDYN found one of them by itself, closer than the smaller of their circles; two the user saved each with its own
     * circle are taken at their word beyond [MIN_RADIUS_M]. Home and work are never one, however close.
     */
    fun same(a: Place, b: Place): Boolean {
        if (a.id == b.id || a.ignored || b.ignored) return false
        if (a.kind != b.kind && a.kind != PlaceKind.OTHER && b.kind != PlaceKind.OTHER) return false
        val within = if (a.anchor && b.anchor) MIN_RADIUS_M else maxOf(MIN_RADIUS_M, minOf(a.radiusM, b.radiusM))
        return Geo.distanceM(a.lat, a.lon, b.lat, b.lon) < within
    }

    fun isKnown(p: Place): Boolean = p.anchor || p.visits >= FREQUENT_VISITS

    fun knownPlaceAt(places: List<Place>, lat: Double, lon: Double): Boolean =
        match(places, lat, lon)?.let(::isKnown) == true

    /**
     * The place at a trip's end (or start). An unknown position becomes a new learnt place;
     * a learnt place's centre drifts towards where the phone actually stays (anchors never move).
     */
    fun placeFor(k: Knowledge, lat: Double, lon: Double, at: Long, arrival: Boolean): Pair<Knowledge, Place> {
        val found = match(k.places, lat, lon)
        if (found == null) {
            val p = Place(
                id = "p${k.nextPlaceNumber}",
                lat = lat, lon = lon, radiusM = AUTO_RADIUS_M,
                visits = if (arrival) 1 else 0, firstSeen = at, lastSeen = at,
            )
            return k.copy(places = k.places + p, nextPlaceNumber = k.nextPlaceNumber + 1) to p
        }
        val n = found.visits + 1
        val updated = if (found.anchor) {
            found.copy(visits = if (arrival) n else found.visits, lastSeen = maxOf(found.lastSeen, at))
        } else {
            val w = 1.0 / (n + 1)
            found.copy(
                lat = found.lat + (lat - found.lat) * w,
                lon = found.lon + (lon - found.lon) * w,
                visits = if (arrival) n else found.visits,
                lastSeen = maxOf(found.lastSeen, at),
            )
        }
        return k.copy(places = k.places.map { if (it.id == found.id) updated else it }) to updated
    }

    /** Adds a stay (arrival → departure) to a place's time histogram. */
    fun addStay(p: Place, from: Long, to: Long, zone: ZoneId): Place {
        if (to <= from) return p
        val hist = IntArray(HOUR_OF_WEEK).also { arr -> p.hourOfWeek.forEachIndexed { i, v -> if (i < HOUR_OF_WEEK) arr[i] = v } }
        var t = from
        val maxSpan = minOf(to, from + 7L * 24 * 3_600_000) // a week is the most one stay can teach
        while (t < maxSpan) {
            val z = Instant.ofEpochMilli(t).atZone(zone)
            val idx = (z.dayOfWeek.value - 1) * 24 + z.hour
            val nextHour = z.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()
            val stepEnd = minOf(nextHour, maxSpan)
            hist[idx] = minOf(HOUR_CAP_MIN, hist[idx] + ((stepEnd - t) / 60_000).toInt())
            t = stepEnd
        }
        return p.copy(hourOfWeek = hist.toList(), stayMinutes = p.stayMinutes + (to - from) / 60_000)
    }

    /**
     * What a learnt place looks like, from when the phone stays there: nights → home; long
     * weekday working hours → work. Null when the evidence is thin. Never for anchors.
     */
    fun guessKind(p: Place, all: List<Place>): PlaceKind? {
        if (p.anchor || p.hourOfWeek.size < HOUR_OF_WEEK || p.visits < 3) return null
        val h = p.hourOfWeek
        fun sum(days: IntRange, hours: IntRange) = days.sumOf { d -> hours.sumOf { hr -> h[d * 24 + hr] } }
        val night = sum(0..6, 1..5)
        val work = sum(0..4, 9..16)
        val homeTaken = all.any { it.kind == PlaceKind.HOME && it.anchor }
        val workTaken = all.any { it.kind == PlaceKind.WORK && it.anchor }
        // At least three nights' worth (3 × 5 h) / three working days' worth (3 × 6 h).
        val bestNight = all.filter { !it.ignored && it.hourOfWeek.size == HOUR_OF_WEEK }
            .maxByOrNull { q -> (0..6).sumOf { d -> (1..5).sumOf { hr -> q.hourOfWeek[d * 24 + hr] } } }
        if (!homeTaken && night >= 3 * 5 * 60 && bestNight?.id == p.id) return PlaceKind.HOME
        if (!workTaken && work >= 3 * 6 * 60 && night < work / 4) return PlaceKind.WORK
        return null
    }
}
