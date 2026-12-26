package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.model.Trip
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil

/** "Leave at 8:12 to be there at 9:00": from the user's own door-to-door times, nothing else. */
data class Leave(
    val route: Route,
    /** The way usually taken: the times are of this one. */
    val variant: Variant,
    val day: LocalDate,
    val leaveMinute: Int,
    val arriveMinute: Int,
    /** Set by the user; otherwise the usual arrival. */
    val arriveByUser: Boolean,
    /** Allowed for the trip. */
    val takesS: Int,
    /** Trips it is worked out from. */
    val n: Int,
    /** Enough trips to say "9 out of 10"; otherwise [takesS] is just the slowest so far. */
    val nineInTen: Boolean,
)

object Departures {
    const val MIN_TRIPS = 5
    private const val SHARE = 0.9
    private const val LOOK_BACK_DAYS = 120
    private const val MAX_TRIPS = 40
    /** Arrivals this far from the target are another kind of trip. */
    private const val SAME_ERRAND_MIN = 90
    /** Traffic is judged by the trips that left about then, when there are enough. */
    private const val SAME_HOUR_MIN = 30
    private const val GRACE_MIN = 15
    private const val NOON = 12 * 60
    private const val DAY_MS = 86_400_000L

    /** The time to leave on [day] (weekdays and weekends apart); [target] null = the usual arrival. */
    fun leave(r: Route, day: LocalDate, zone: ZoneId, now: Long, target: Int? = null): Leave? {
        val weekend = day.dayOfWeek.value >= 6
        val all = r.variants.flatMap { v -> v.timed.map { v to it } }
            .filter { (_, t) ->
                val s = at(t.start, zone)
                t.start >= now - LOOK_BACK_DAYS * DAY_MS && (s.dayOfWeek.value >= 6) == weekend && s.toLocalDate() == at(t.end, zone).toLocalDate()
            }.sortedByDescending { it.second.start }
        val key = all.take(8).groupingBy { it.first.key }.eachCount().maxByOrNull { it.value }?.key ?: return null
        val variant = all.first { it.first.key == key }.first
        val own = all.filter { it.first.key == key }.map { it.second }.take(MAX_TRIPS)
        if (own.size < MIN_TRIPS) return null
        val arrive = target ?: (own.map { minute(it.end, zone) }.sorted()[own.size / 2] + 2) / 5 * 5
        val same = own.filter { abs(minute(it.end, zone) - arrive) <= SAME_ERRAND_MIN }
        if (same.size < MIN_TRIPS) return null
        var used = same
        fun leaveAt() = Math.floorDiv(arrive * 60 - allow(used), 60)
        val first = leaveAt()
        same.filter { abs(minute(it.start, zone) - first) <= SAME_HOUR_MIN }.let { if (rank(it.size) <= it.size) used = it }
        val minute = leaveAt()
        if (minute < 0) return null
        return Leave(r, variant, day, minute, arrive, target != null, allow(used), used.size, rank(used.size) <= used.size)
    }

    /** The trip to expect next, from [here] (null = not at a known place): today's still to come, or tomorrow's first. */
    fun next(k: Knowledge, routes: List<Route>, zone: ZoneId, now: Long, here: String?, targets: Map<String, Int>): Leave? {
        val today = at(now, zone).toLocalDate()
        val minuteNow = minute(now, zone)
        fun on(day: LocalDate) = routes.mapNotNull { r ->
            // Nobody is late for home: only when the user set a time.
            if (r.to.kind == PlaceKind.HOME && r.key !in targets) null
            else if (!habitual(k, r, day, today, zone)) null
            else leave(r, day, zone, now, targets[r.key])
        }
        val pending = on(today).filter { l -> l.route.from.id == here && l.route.trips.none { at(it.start, zone).toLocalDate() == today } }
        pending.filter { it.leaveMinute >= minuteNow - GRACE_MIN }.minByOrNull { it.leaveMinute }?.let { return it }
        // Late this morning: tomorrow's time would only confuse.
        if (minuteNow < NOON) return null
        return on(today.plusDays(1)).minByOrNull { it.leaveMinute }
    }

    /** Travelled on at least half of the same weekdays lately (so not on the day worked from home); with a short history, of the same kind of days. */
    fun habitual(k: Knowledge, r: Route, day: LocalDate, today: LocalDate, zone: ZoneId): Boolean {
        val start = k.trips.minOfOrNull { it.start }?.let { at(it, zone).toLocalDate() } ?: return false
        val went = r.trips.map { at(it.start, zone).toLocalDate() }.toSet()
        fun past(days: Int) = (1L..days).map { today.minusDays(it) }.filter { it >= start }
        val same = past(42).filter { it.dayOfWeek == day.dayOfWeek }
        if (same.size >= 3) return same.count { it in went } * 2 >= same.size
        val kind = past(28).filter { (it.dayOfWeek.value >= 6) == (day.dayOfWeek.value >= 6) }
        return kind.size >= MIN_TRIPS && kind.count { it in went } * 2 >= kind.size
    }

    /** The place in the ranking that a new trip stays under 9 times out of 10; beyond [n] = too few to know. */
    private fun rank(n: Int) = ceil(SHARE * (n + 1) - 1e-9).toInt()

    private fun allow(trips: List<Trip>): Int = trips.map { it.durationS }.sorted().let { it[minOf(rank(it.size), it.size) - 1] }

    private fun at(t: Long, zone: ZoneId) = Instant.ofEpochMilli(t).atZone(zone)
    private fun minute(t: Long, zone: ZoneId) = Insights.minuteOfDay(t, zone)
}
