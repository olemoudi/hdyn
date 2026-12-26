package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.model.TrialOutcome
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.core.roads.MapAdvice
import es.makensi.hdyn.core.transit.TransitAdvice
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** "Hey, did you notice?" — one thing the data shows, phrased by the UI. [id] is stable, for dismissing. */
sealed interface Insight {
    val id: String
    /** Where it is shown: Home is for what the user can act on. */
    val where: Where
    /** Bigger first; for advice, the seconds a year it is worth. */
    val weight: Int
    /** Seconds a year following it would save; 0 when it is not that kind of thing. */
    val yearS: Int get() = 0

    enum class Where { HOME, ROUTE, PLACES }

    /** Something to do differently, worth [yearS] a year. */
    sealed interface Advice : Insight {
        val route: Route
        override val where get() = Where.HOME
        override val weight get() = yearS
    }

    data class FasterVariant(override val route: Route, val c: Comparison, override val yearS: Int) : Advice {
        override val id = "faster:${route.key}:${c.faster.key}:${c.slower.key}"
    }

    /** Leaving before [splitMinute] (minutes of the day) takes [deltaS] less, or more if [earlierIsFaster] is false. */
    data class DepartureTime(
        override val route: Route,
        val variant: Variant,
        val splitMinute: Int,
        val earlierIsFaster: Boolean,
        val deltaS: Int,
        val nEarly: Int,
        val nLate: Int,
        override val yearS: Int,
    ) : Advice {
        override val id = "departure:${route.key}:${variant.key}:${splitMinute / 15}"
    }

    /** The map knows a way the user has not tried that should be quicker. */
    data class MapRoute(val advice: MapAdvice, val p: MapAdvice.Proposal, override val yearS: Int) : Advice {
        override val route get() = advice.route
        override val id = "map:${advice.route.key}:${advice.own.key}:fast"
    }

    /** By the timetable, public transport the user has not tried should be clearly quicker, door to door. */
    data class TransitRoute(val advice: TransitAdvice, val savedS: Int, override val yearS: Int) : Advice {
        override val route get() = advice.route
        override val id = "transit:${advice.route.key}:${advice.own.key}:${advice.check.legs.joinToString("+") { it.net.name + it.line }}"
    }

    /** A trial came to its answer ([Trials]). */
    data class TrialResult(val route: Route, val trial: Trial) : Insight {
        override val id = "trial:${trial.id}"
        override val where = Where.HOME
        override val weight = 100_000_000 // the user asked for it
    }

    data class SlowDay(val route: Route, val variant: Variant, val day: DayOfWeek, val deltaS: Int, val n: Int) : Insight {
        override val id = "slowday:${route.key}:${variant.key}:$day"
        override val where = Where.ROUTE
        override val weight = deltaS
    }

    /** The same way, recently vs before: [deltaS] > 0 means it got slower. */
    data class Trend(val route: Route, val variant: Variant, val deltaS: Int, val recentN: Int, val beforeN: Int) : Insight {
        override val id = "trend:${route.key}:${variant.key}:${if (deltaS > 0) "up" else "down"}"
        override val where = Where.ROUTE
        override val weight = kotlin.math.abs(deltaS)
    }

    /**
     * A learnt place worth keeping as an anchor: much time there ([byTime]) or many visits, even short ones.
     * Home and work have their own question ([PlaceGuess]).
     */
    data class SuggestPlace(val place: Place, val stats: PlaceStats, val byTime: Boolean, val near: Near?) : Insight {
        override val id = "suggest:${place.id}"
        override val where = Where.PLACES
        override val weight = 2
    }

    /** A spot visited often but briefly (stops inside trips), not a place yet. */
    data class SuggestSpot(val spot: Spot, val near: Near?) : Insight {
        override val id = "suggest:${spot.key}"
        override val where = Where.PLACES
        override val weight = 1
    }

    /** On Home: one tap that makes everything else better. Never notified. */
    data class PlaceGuess(val place: Place, val kind: PlaceKind) : Insight {
        override val id = "placeguess:${place.id}:$kind"
        override val where = Where.HOME
        override val weight = 200_000_000
    }
}

/** Where something is, in the user's own terms: the nearest anchor and how far. */
data class Near(val place: Place, val distanceM: Int)

object Insights {
    fun nearestAnchor(places: List<Place>, lat: Double, lon: Double, except: String? = null): Near? =
        places.filter { it.anchor && it.id != except }
            .map { Near(it, es.makensi.hdyn.core.geo.Geo.distanceM(it.lat, it.lon, lat, lon).toInt()) }
            .minByOrNull { it.distanceM }

    /** Advice worth less than this a year is not worth reading. */
    const val MIN_YEAR_S = 2 * 3600

    /**
     * Evidence asked of a finding that was looked for among many (every departure time, every day of the week) and
     * again after every trip; the more places searched, the more proof. Set by `FalseFindingsTest`.
     */
    const val SEARCHED_Z = 3.7
    const val TREND_Z = 3.4

    const val MIN_SPLIT_SIDE = 5
    /** Departures this far from the usual one are another kind of trip: nobody leaves at noon to skip the rush. */
    const val DEPARTURE_WINDOW_MIN = 90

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

    fun of(k: Knowledge, routes: List<Route>, zone: ZoneId, dismissed: Set<String> = emptySet(),
        now: Long = k.trips.maxOfOrNull { it.end } ?: 0L,
        map: List<MapAdvice> = emptyList(),
        transit: List<TransitAdvice> = emptyList(),
    ): List<Insight> {
        val out = ArrayList<Insight>()
        val trying = k.trials.filter { it.endedAt == null }.map { "${it.from}>${it.to}" }.toSet()
        fun year(savedS: Int, trips: List<Trip>) = (savedS * Yearly.trips(trips, now)).toInt()
        // Shorter but no quicker is said on the route's screen, not here.
        for (a in map) a.best?.takeIf { !it.byDistance }?.let { out += Insight.MapRoute(a, it, year(it.savedS, a.own.trips)) }
        for (a in transit) a.savedS?.let { out += Insight.TransitRoute(a, it, year(it, a.own.trips)) }
        for (r in routes) {
            fastestWin(r, now)?.let { win ->
                val share = recentShare(r.variants.flatMap { it.timed }) { it in win.faster.timed }
                if (share == null || share < HABIT_SHARE) out += Insight.FasterVariant(r, win, year(win.medianDeltaS, win.slower.trips))
            }
            for (v in r.variants) {
                departure(r, v, zone, now)?.let { d ->
                    val share = recentShare(v.timed) { t -> (minuteOfDay(t.start, zone) < d.splitMinute) == d.earlierIsFaster }
                    if (share == null || share < HABIT_SHARE) out += d
                }
                slowDay(r, v, zone)?.let(out::add)
                trend(r, v, now)?.let(out::add)
            }
        }
        // What is being tried needs no more advice; what saves little is not worth the reading.
        out.removeAll { it is Insight.Advice && (it.yearS < MIN_YEAR_S || it.route.key in trying) }

        for (t in k.trials) {
            if (t.outcome == null || t.outcome == TrialOutcome.DROPPED) continue
            routes.firstOrNull { it.from.id == t.from && it.to.id == t.to }?.let { out += Insight.TrialResult(it, t) }
        }
        val guessed = HashSet<String>()
        for (p in k.places) {
            val kind = Places.guessKind(p, k.places) ?: continue
            out += Insight.PlaceGuess(p, kind)
            guessed += p.id
        }
        val stats = PlaceTime.stats(k, zone, now)
        for (p in k.places) {
            if (p.anchor || p.ignored || p.id in guessed) continue
            val st = stats[p.id] ?: continue
            val byTime = st.last4WeeksS >= SUGGEST_TIME_S && st.visitsLast4Weeks >= SUGGEST_TIME_VISITS
            if (byTime || st.visitsLast4Weeks >= SUGGEST_VISITS) out += Insight.SuggestPlace(p, st, byTime, nearestAnchor(k.places, p.lat, p.lon, p.id))
        }
        Spots.frequent(k, zone, now).forEach { out += Insight.SuggestSpot(it, nearestAnchor(k.places, it.lat, it.lon)) }
        return out.filter { it.id !in dismissed }.sortedByDescending { it.weight }
    }

    /** The win worth most a year: a consistent one at similar hours, over a way really used lately. */
    fun fastestWin(r: Route, now: Long): Comparison? =
        r.comparisons.filter { it.consistent && it.matched }.maxByOrNull { it.medianDeltaS * Yearly.trips(it.slower.trips, now) }

    /** Share of the latest timed trips that match [p]; null with too few trips to call it a habit. */
    fun recentShare(trips: List<Trip>, p: (Trip) -> Boolean): Double? {
        val last = trips.sortedByDescending { it.start }.take(HABIT_TRIPS)
        if (last.size < HABIT_MIN) return null
        return last.count(p).toDouble() / last.size
    }

    /**
     * Does leaving earlier (or later) pay? Tries every quarter-hour split of the weekday departures around the
     * usual one and keeps the clearest; having searched, it asks for more proof ([SEARCHED_Z]).
     */
    fun departure(r: Route, v: Variant, zone: ZoneId, now: Long): Insight.DepartureTime? {
        val weekday = v.timed.filter { Instant.ofEpochMilli(it.start).atZone(zone).dayOfWeek.value <= 5 }
        if (weekday.size < 2 * MIN_SPLIT_SIDE) return null
        val usual = weekday.map { minuteOfDay(it.start, zone) }.sorted()[weekday.size / 2]
        val trips = weekday.filter { kotlin.math.abs(minuteOfDay(it.start, zone) - usual) <= DEPARTURE_WINDOW_MIN }
        var best: Insight.DepartureTime? = null
        var bestZ = SEARCHED_Z
        for (split in trips.map { minuteOfDay(it.start, zone) / 15 * 15 }.distinct()) {
            val (before, after) = trips.partition { minuteOfDay(it.start, zone) < split }
            if (before.size < MIN_SPLIT_SIDE || after.size < MIN_SPLIT_SIDE) continue
            val early = before.map { it.durationS }
            val late = after.map { it.durationS }
            val delta = Stats.of(late)!!.medianS - Stats.of(early)!!.medianS
            if (kotlin.math.abs(delta) < 2 * Routes.MIN_DELTA_S) continue
            val earlier = delta > 0
            val z = if (earlier) Stats.evidence(early, late) else Stats.evidence(late, early)
            if (z < bestZ) continue
            bestZ = z
            val year = kotlin.math.abs(delta) * Yearly.trips(if (earlier) after else before, now)
            best = Insight.DepartureTime(r, v, split, earlier, kotlin.math.abs(delta), early.size, late.size, year.toInt())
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
            if (Stats.evidence(others, trips.map { it.durationS }) < SEARCHED_Z) continue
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
        val z = if (delta > 0) Stats.evidence(before, recent) else Stats.evidence(recent, before)
        if (z < TREND_Z) return null
        return Insight.Trend(r, v, delta, recent.size, before.size)
    }

    fun minuteOfDay(t: Long, zone: ZoneId): Int = Instant.ofEpochMilli(t).atZone(zone).let { it.hour * 60 + it.minute }
}
