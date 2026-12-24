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
    /** Good news (a "well done"), not something to change. */
    val positive: Boolean get() = false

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
        override val positive get() = deltaS < 0
    }

    /**
     * Well done: of the ways measured for [route], the one the user already takes lately ([c].faster) is
     * consistently the quickest — by [c].medianDeltaS over the next best.
     */
    data class AlreadyBest(val route: Route, val c: Comparison, val recentShare: Double) : Insight {
        override val id = "best:${route.key}:${c.faster.key}"
        override val weight = c.medianDeltaS / 2
        override val positive get() = true
    }

    /** Well done: there is a clearly better time to leave, and the user already leaves then. */
    data class GoodTiming(val d: DepartureTime, val recentShare: Double) : Insight {
        override val id = "goodtiming:${d.route.key}:${d.variant.key}:${d.splitMinute / 15}"
        override val weight = d.deltaS / 2
        override val positive get() = true
    }

    /**
     * A learnt place worth keeping as an anchor: much time there ([byTime]) or many visits, even short ones.
     * Home and work have their own question ([PlaceGuess]).
     */
    data class SuggestPlace(val place: Place, val stats: PlaceStats, val byTime: Boolean, val near: Near?) : Insight {
        override val id = "suggest:${place.id}"
        override val weight = 3_000
    }

    /** A spot visited often but briefly (stops inside trips), not a place yet. */
    data class SuggestSpot(val spot: Spot, val near: Near?) : Insight {
        override val id = "suggest:${spot.key}"
        override val weight = 2_500
    }

    /** The map knows a way the user has not tried that should be quicker, or clearly shorter. */
    data class MapRoute(val advice: es.makensi.hdyn.core.roads.MapAdvice, val p: es.makensi.hdyn.core.roads.MapAdvice.Proposal) : Insight {
        override val id = "map:${advice.route.key}:${advice.own.key}:${if (p.byDistance) "short" else "fast"}"
        override val weight = maxOf(p.savedS, 60)
    }

    /** By the timetable, public transport the user has not tried should be clearly quicker, door to door. */
    data class TransitRoute(val advice: es.makensi.hdyn.core.transit.TransitAdvice, val savedS: Int) : Insight {
        override val id = "transit:${advice.route.key}:${advice.own.key}:${advice.check.legs.joinToString("+") { it.net.name + it.line }}"
        override val weight = savedS
    }

    data class PlaceGuess(val place: Place, val kind: PlaceKind) : Insight {
        override val id = "placeguess:${place.id}:$kind"
        override val weight = 10_000 // asking costs one tap and makes everything else better
    }
}

/** Where something is, in the user's own terms: the nearest anchor and how far. */
data class Near(val place: Place, val distanceM: Int)

object Insights {
    fun nearestAnchor(places: List<Place>, lat: Double, lon: Double, except: String? = null): Near? =
        places.filter { it.anchor && it.id != except }
            .map { Near(it, es.makensi.hdyn.core.geo.Geo.distanceM(it.lat, it.lon, lat, lon).toInt()) }
            .minByOrNull { it.distanceM }

    const val MIN_SPLIT_SIDE = 3
    const val DEPARTURE_MIN_TRIPS = 8

    /** Recent = the last [RECENT_DAYS]; before = the [BEFORE_DAYS] ahead of it. */
    const val RECENT_DAYS = 28
    const val BEFORE_DAYS = 84

    /** "Lately" for habits: the last [HABIT_TRIPS] timed trips (at least [HABIT_MIN]), [HABIT_SHARE] of them. */
    const val HABIT_TRIPS = 8
    const val HABIT_MIN = 5
    const val HABIT_SHARE = 0.7

    /** A place is worth suggesting with this much time in the last 4 weeks over a few visits, or many visits. */
    const val SUGGEST_TIME_S = 4 * 3600L
    const val SUGGEST_TIME_VISITS = 3
    const val SUGGEST_VISITS = 6

    fun of(k: Knowledge, routes: List<Route>, zone: ZoneId, dismissed: Set<String> = emptySet(), now: Long? = null,
        map: List<es.makensi.hdyn.core.roads.MapAdvice> = emptyList(),
        transit: List<es.makensi.hdyn.core.transit.TransitAdvice> = emptyList(),
    ): List<Insight> {
        val out = ArrayList<Insight>()
        for (a in map) a.best?.let { out += Insight.MapRoute(a, it) }
        for (a in transit) a.savedS?.let { out += Insight.TransitRoute(a, it) }
        val guessed = HashSet<String>()
        for (p in k.places) {
            val kind = Places.guessKind(p, k.places) ?: continue
            out += Insight.PlaceGuess(p, kind)
            guessed += p.id
        }
        if (now != null) {
            val stats = PlaceTime.stats(k, zone, now)
            for (p in k.places) {
                if (p.anchor || p.ignored || p.id in guessed) continue
                val st = stats[p.id] ?: continue
                val byTime = st.last4WeeksS >= SUGGEST_TIME_S && st.visitsLast4Weeks >= SUGGEST_TIME_VISITS
                if (byTime || st.visitsLast4Weeks >= SUGGEST_VISITS) out += Insight.SuggestPlace(p, st, byTime, nearestAnchor(k.places, p.lat, p.lon, p.id))
            }
            Spots.frequent(k, zone, now).forEach { out += Insight.SuggestSpot(it, nearestAnchor(k.places, it.lat, it.lon)) }
        }
        for (r in routes) {
            // One card per route: the clearest win of its fastest way (the others are on the route screen) —
            // or, when that way is already the habit, a well done instead of advice already followed.
            fastestWin(r)?.let { win ->
                val share = recentShare(r.variants.flatMap { it.timed }) { it in win.faster.timed }
                out += if (share != null && share >= HABIT_SHARE) Insight.AlreadyBest(r, win, share) else Insight.FasterVariant(r, win)
            }
            for (v in r.variants) {
                departure(r, v, zone)?.let { d ->
                    val share = recentShare(v.timed) { t -> (minuteOfDay(t.start, zone) < d.splitMinute) == d.earlierIsFaster }
                    out += if (share != null && share >= HABIT_SHARE) Insight.GoodTiming(d, share) else d
                }
                slowDay(r, v, zone)?.let(out::add)
                if (now != null) trend(r, v, now)?.let(out::add)
            }
        }
        return out.filter { it.id !in dismissed }.sortedByDescending { it.weight }
    }

    /** The route's fastest way: its widest consistent win, or null when nothing is clearly faster. */
    fun fastestWin(r: Route): Comparison? =
        r.comparisons.filter { it.consistent }.groupBy { it.faster.key }.values
            .map { wins -> wins.maxBy { it.medianDeltaS } }
            .maxByOrNull { it.medianDeltaS }

    /** Share of the latest timed trips that match [p]; null with too few trips to call it a habit. */
    fun recentShare(trips: List<es.makensi.hdyn.core.model.Trip>, p: (es.makensi.hdyn.core.model.Trip) -> Boolean): Double? {
        val last = trips.sortedByDescending { it.start }.take(HABIT_TRIPS)
        if (last.size < HABIT_MIN) return null
        return last.count(p).toDouble() / last.size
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
