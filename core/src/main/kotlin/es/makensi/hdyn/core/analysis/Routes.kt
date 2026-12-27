package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.places.Places
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** Which trips to look at: departure days and a departure time-of-day window (minutes, may cross midnight). */
data class TripFilter(
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val fromMinute: Int = 0,
    val toMinute: Int = 24 * 60,
) {
    val isAll: Boolean get() = days.size == 7 && fromMinute == 0 && toMinute == 24 * 60

    fun accepts(t: Trip, zone: ZoneId): Boolean {
        val z = Instant.ofEpochMilli(t.start).atZone(zone)
        if (z.dayOfWeek !in days) return false
        val m = z.hour * 60 + z.minute
        return if (fromMinute <= toMinute) m in fromMinute until toMinute else m >= fromMinute || m < toMinute
    }

    companion object {
        val WEEKDAYS = DayOfWeek.entries.filter { it.value <= 5 }.toSet()
        val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    }
}

/** One way of doing a route: a mode and a path. */
data class Variant(
    /** Stable while its first trip exists: names the user gives are kept under it. */
    val key: String,
    val mode: Mode,
    val trips: List<Trip>,
    /** Trips that count for timing (not excluded, start known within [Routes.MAX_START_DOUBT_S]). */
    val timed: List<Trip>,
    val stats: Stats?,
    val name: String?,
    /** A letter for unnamed variants: A, B, C… by number of trips. */
    val letter: Char,
    val medianDistanceM: Int,
)

data class Comparison(
    val faster: Variant,
    val slower: Variant,
    val medianDeltaS: Int,
    /** P(a trip by [faster] beats one by [slower]). */
    val probability: Double,
    /** Judged on trips that left at similar times (otherwise on all of them). */
    val matched: Boolean = false,
    /** Standard errors ([Stats.evidence]): grows with the trips, so a few lucky ones do not make a winner. */
    val evidence: Double = 0.0,
) {
    val consistent: Boolean get() = probability >= Routes.CONSISTENT_P && medianDeltaS >= Routes.MIN_DELTA_S && evidence >= Routes.SURE_Z
}

data class Route(
    val from: Place,
    val to: Place,
    val variants: List<Variant>,
    val comparisons: List<Comparison>,
) {
    val key: String get() = "${from.id}>${to.id}"
    val trips: List<Trip> get() = variants.flatMap { it.trips }
    val lastTripAt: Long get() = trips.maxOfOrNull { it.start } ?: 0
}

object Routes {
    /** A departure noticed later than this is not timed (the duration would be a guess). */
    const val MAX_START_DOUBT_S = 240
    /** Trips per variant before comparing it. */
    const val MIN_TRIPS = 3
    const val CONSISTENT_P = 0.75
    const val MIN_DELTA_S = 60
    /**
     * Evidence needed to call one way faster. High because it is looked at again after every trip: with it, a
     * year of trips without any real difference hardly ever yields a "finding" (`FalseFindingsTest`).
     */
    const val SURE_Z = 3.0

    fun timed(t: Trip): Boolean = !t.excluded && t.startUncertaintyS <= MAX_START_DOUBT_S

    /** Every route between two known places, most travelled first. */
    /** Routes look at the last two years: roads, lines and habits change, and the work stays bounded for good. */
    const val HORIZON_DAYS = 730

    fun of(k: Knowledge, zone: ZoneId, filter: TripFilter = TripFilter()): List<Route> {
        val byId = k.places.associateBy { it.id }
        val since = (k.trips.maxOfOrNull { it.end } ?: 0L) - HORIZON_DAYS * 86_400_000L
        return k.trips
            .filter { it.start >= since && it.track.isNotEmpty() }
            .filter { it.fromPlace != null && it.toPlace != null && it.fromPlace != it.toPlace }
            .groupBy { it.fromPlace!! to it.toPlace!! }
            .mapNotNull { (key, trips) ->
                val from = byId[key.first] ?: return@mapNotNull null
                val to = byId[key.second] ?: return@mapNotNull null
                if (from.ignored || to.ignored) return@mapNotNull null
                if (!Places.isKnown(from) || !Places.isKnown(to)) return@mapNotNull null
                route(from, to, trips, k.variantNames, zone, filter)
            }
            .filter { it.trips.isNotEmpty() }
            .sortedWith(compareByDescending<Route> { it.trips.size }.thenByDescending { it.lastTripAt })
    }

    fun route(from: Place, to: Place, trips: List<Trip>, names: Map<String, String>, zone: ZoneId, filter: TripFilter): Route =
        route(from, to, trips, names, zone) { filter.accepts(it, zone) }

    fun route(from: Place, to: Place, trips: List<Trip>, names: Map<String, String>, zone: ZoneId, accepts: (Trip) -> Boolean): Route {
        // Variants are found over all trips (so they keep their identity whatever the filter),
        // then the filter picks which trips each one shows and times.
        val clusters = variantsOf(trips.sortedBy { it.start })
        val variants = clusters
            .map { c ->
                val shown = c.trips.filter(accepts)
                val timed = shown.filter(::timed)
                Variant(
                    key = c.key, mode = c.mode, trips = shown, timed = timed,
                    stats = Stats.of(timed.map { it.durationS }),
                    name = names[c.key], letter = 'A',
                    medianDistanceM = shown.map { it.distanceM }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] },
                )
            }
            .filter { it.trips.isNotEmpty() }
            .sortedByDescending { it.trips.size }
            .mapIndexed { i, v -> v.copy(letter = 'A' + minOf(i, 25)) }
        return Route(from, to, variants, compare(variants, zone))
    }

    /** Departures this close in time of day (and both on weekdays, or both at weekends) are compared. */
    const val MATCH_MINUTES = 15
    const val MIN_MATCHED_PAIRS = 6

    /** The head-to-head of two variants: who wins how often, and by how much. */
    data class HeadToHead(val probability: Double, val medianDeltaS: Int, val matched: Boolean, val evidence: Double)

    /**
     * P(a trip by [a] beats one by [b]) and the median of their differences, over pairs that
     * left at a similar time on a similar kind of day, so rush hour does not decide which way
     * looks faster. All pairs when too few match.
     */
    fun headToHead(a: List<Trip>, b: List<Trip>, zone: ZoneId): HeadToHead {
        fun key(t: Trip): Pair<Int, Boolean> {
            val z = Instant.ofEpochMilli(t.start).atZone(zone)
            return (z.hour * 60 + z.minute) to (z.dayOfWeek.value >= 6)
        }
        val diffs = ArrayList<Int>()
        for (x in a) {
            val kx = key(x)
            for (y in b) {
                val ky = key(y)
                if (kx.second != ky.second || kotlin.math.abs(kx.first - ky.first) > MATCH_MINUTES) continue
                diffs += y.durationS - x.durationS
            }
        }
        if (diffs.size >= MIN_MATCHED_PAIRS) {
            val p = diffs.sumOf { if (it > 0) 1.0 else if (it == 0) 0.5 else 0.0 } / diffs.size
            // The proof compares like with like too: half-hour groups, weekdays and weekends apart.
            fun groups(l: List<Trip>) = l.groupBy({ key(it).let { (m, weekend) -> m / 30 to weekend } }, { it.durationS })
            val ga = groups(a); val gb = groups(b)
            val z = Stats.evidence(ga.keys.intersect(gb.keys).map { ga.getValue(it) to gb.getValue(it) })
            return HeadToHead(p, Stats.quantile(diffs.sorted(), 0.5), matched = true, evidence = z)
        }
        val da = a.map { it.durationS }; val db = b.map { it.durationS }
        return HeadToHead(Stats.probabilityFaster(da, db), (Stats.of(db)?.medianS ?: 0) - (Stats.of(da)?.medianS ?: 0), matched = false, evidence = Stats.evidence(da, db))
    }

    /** Every pair of well-measured variants, the winner first; clearest wins first. */
    fun compare(variants: List<Variant>, zone: ZoneId): List<Comparison> {
        val measured = variants.filter { (it.stats?.n ?: 0) >= MIN_TRIPS }
        val out = ArrayList<Comparison>()
        for (i in measured.indices) for (j in i + 1 until measured.size) {
            val h = headToHead(measured[i].timed, measured[j].timed, zone)
            out += if (h.probability >= 0.5) Comparison(measured[i], measured[j], h.medianDeltaS, h.probability, h.matched, h.evidence)
            else Comparison(measured[j], measured[i], -h.medianDeltaS, 1 - h.probability, h.matched, -h.evidence)
        }
        return out.sortedWith(compareByDescending<Comparison> { it.consistent }.thenByDescending { it.medianDeltaS })
    }

    class Cluster(val key: String, val mode: Mode, val samples: MutableList<Set<Long>>, val trips: MutableList<Trip>)

    /**
     * Greedy, oldest first: a trip joins the variant of its mode family it shares most cells
     * with (compared with the variant's first few trips, so one odd track does not split it).
     */
    fun variantsOf(trips: List<Trip>): List<Cluster> {
        val out = ArrayList<Cluster>()
        for (t in trips) {
            val fam = Paths.family(t.effectiveMode)
            val cells = Paths.cells(t)
            val hit = out.filter { it.mode == fam }
                .map { c -> c to c.samples.maxOf { Paths.jaccard(it, cells) } }
                .filter { it.second >= Paths.SAME_WAY }
                .maxByOrNull { it.second }?.first
            if (hit != null) {
                hit.trips += t
                if (hit.samples.size < 5) hit.samples += cells
            } else out += Cluster("${fam.name.lowercase()}:${t.id}", fam, mutableListOf(cells), mutableListOf(t))
        }
        return out
    }
}
