package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.places.Places
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** "Hey, did you notice?" — one thing the data shows, phrased by the UI. [id] is stable, for dismissing. */
sealed interface Insight {
    val id: String
    /** Bigger first. Roughly seconds saved per trip, so different kinds compare. */
    val weight: Int

    data class FasterVariant(val route: Route, val c: Comparison) : Insight {
        override val id = "faster:${route.key}:${c.faster.key}:${c.slower.key}"
        override val weight = c.medianDeltaS
    }

    /** Leaving before [splitMinute] (minutes of the day) takes [deltaS] less, or more if [earlierIsFaster] is false. */
    data class DepartureTime(
        val route: Route,
        val variant: Variant,
        val splitMinute: Int,
        val earlierIsFaster: Boolean,
        val deltaS: Int,
        val probability: Double,
        val nEarly: Int,
        val nLate: Int,
    ) : Insight {
        override val id = "departure:${route.key}:${variant.key}:${splitMinute / 15}"
        override val weight = deltaS
    }

    data class SlowDay(val route: Route, val variant: Variant, val day: DayOfWeek, val deltaS: Int, val n: Int) : Insight {
        override val id = "slowday:${route.key}:${variant.key}:$day"
        override val weight = deltaS / 2
    }

    /** The same way, recently vs before: [deltaS] > 0 means it got slower. */
    data class Trend(val route: Route, val variant: Variant, val deltaS: Int, val recentN: Int, val beforeN: Int, val probability: Double) : Insight {
        override val id = "trend:${route.key}:${variant.key}:${if (deltaS > 0) "up" else "down"}"
        override val weight = kotlin.math.abs(deltaS)
    }

    data class PlaceGuess(val place: Place, val kind: PlaceKind) : Insight {
        override val id = "placeguess:${place.id}:$kind"
        override val weight = 10_000 // asking costs one tap and makes everything else better
    }
}

object Insights {
    const val MIN_SPLIT_SIDE = 3
    const val DEPARTURE_MIN_TRIPS = 8

    /** Recent = the last [RECENT_DAYS]; before = the [BEFORE_DAYS] ahead of it. */
    const val RECENT_DAYS = 28
    const val BEFORE_DAYS = 84

    fun of(k: Knowledge, routes: List<Route>, zone: ZoneId, dismissed: Set<String> = emptySet(), now: Long? = null): List<Insight> {
        val out = ArrayList<Insight>()
        for (p in k.places) {
            val kind = Places.guessKind(p, k.places) ?: continue
            out += Insight.PlaceGuess(p, kind)
        }
        for (r in routes) {
            // One card per route: the clearest win of its fastest way (the others are on the route screen).
            r.comparisons.filter { it.consistent }.groupBy { it.faster.key }.values
                .map { wins -> wins.maxBy { it.medianDeltaS } }
                .maxByOrNull { it.medianDeltaS }
                ?.let { out += Insight.FasterVariant(r, it) }
            for (v in r.variants) {
                departure(r, v, zone)?.let(out::add)
                slowDay(r, v, zone)?.let(out::add)
                if (now != null) trend(r, v, now)?.let(out::add)
            }
        }
        return out.filter { it.id !in dismissed }.sortedByDescending { it.weight }
    }

    /**
     * Does leaving earlier pay? Tries every quarter-hour split of the variant's departures and
     * keeps the one where the two sides differ most and consistently.
     */
    fun departure(r: Route, v: Variant, zone: ZoneId): Insight.DepartureTime? {
        if (v.timed.size < DEPARTURE_MIN_TRIPS) return null
        val pts = v.timed.map { minuteOfDay(it.start, zone) to it.durationS }.sortedBy { it.first }
        var best: Insight.DepartureTime? = null
        val candidates = pts.map { it.first / 15 * 15 }.distinct()
        for (split in candidates) {
            val early = pts.filter { it.first < split }.map { it.second }
            val late = pts.filter { it.first >= split }.map { it.second }
            if (early.size < MIN_SPLIT_SIDE || late.size < MIN_SPLIT_SIDE) continue
            val mE = Stats.of(early)!!.medianS
            val mL = Stats.of(late)!!.medianS
            val earlierFaster = mE < mL
            val delta = kotlin.math.abs(mL - mE)
            val p = if (earlierFaster) Stats.probabilityFaster(early, late) else Stats.probabilityFaster(late, early)
            if (p < Routes.CONSISTENT_P || delta < 2 * Routes.MIN_DELTA_S) continue
            if (best == null || delta > best.deltaS) {
                best = Insight.DepartureTime(r, v, split, earlierFaster, delta, p, early.size, late.size)
            }
        }
        return best
    }

    fun slowDay(r: Route, v: Variant, zone: ZoneId): Insight.SlowDay? {
        if (v.timed.size < 9) return null
        val byDay = v.timed.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).dayOfWeek }
        var best: Insight.SlowDay? = null
        for ((day, trips) in byDay) {
            if (trips.size < 3) continue
            val others = v.timed.filter { it !in trips }.map { it.durationS }
            if (others.size < 6) continue
            val mDay = Stats.of(trips.map { it.durationS })!!.medianS
            val mOther = Stats.of(others)!!.medianS
            val delta = mDay - mOther
            if (delta < 3 * 60 || delta < mOther * 0.15) continue
            if (Stats.probabilityFaster(others, trips.map { it.durationS }) < Routes.CONSISTENT_P) continue
            if (best == null || delta > best.deltaS) best = Insight.SlowDay(r, v, day, delta, trips.size)
        }
        return best
    }

    /** Has this way become slower or faster lately? Needs a few trips on each side and a clear, consistent change. */
    fun trend(r: Route, v: Variant, now: Long): Insight.Trend? {
        val recentFrom = now - RECENT_DAYS * 86_400_000L
        val beforeFrom = recentFrom - BEFORE_DAYS * 86_400_000L
        val recent = v.timed.filter { it.start >= recentFrom }.map { it.durationS }
        val before = v.timed.filter { it.start in beforeFrom until recentFrom }.map { it.durationS }
        if (recent.size < 4 || before.size < 6) return null
        val delta = Stats.of(recent)!!.medianS - Stats.of(before)!!.medianS
        if (kotlin.math.abs(delta) < 2 * Routes.MIN_DELTA_S) return null
        val p = if (delta > 0) Stats.probabilityFaster(before, recent) else Stats.probabilityFaster(recent, before)
        if (p < 0.7) return null
        return Insight.Trend(r, v, delta, recent.size, before.size, p)
    }

    fun minuteOfDay(t: Long, zone: ZoneId): Int = Instant.ofEpochMilli(t).atZone(zone).let { it.hour * 60 + it.minute }
}
