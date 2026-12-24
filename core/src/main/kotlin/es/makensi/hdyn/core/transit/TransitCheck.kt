package es.makensi.hdyn.core.transit

import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.roads.Corridor
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

@Serializable
data class TransitLeg(val net: TransitNet, val line: String, val from: String, val to: String, val halts: Int, val rideS: Int)

/** Leaving at [minute] (of the day) instead of the usual one takes [savedS] less. */
@Serializable
data class BetterLeave(val minute: Int, val savedS: Int)

/** What the timetables say about a route: all that is kept once they are deleted. Derived: not in the backup. */
@Serializable
data class TransitCheck(
    val routeKey: String,
    val at: Long,
    val fromLat: Double,
    val fromLon: Double,
    val toLat: Double,
    val toLon: Double,
    val day: DayType,
    /** Minute of the day the user usually leaves; past 1440 for the small hours. */
    val leaveMinute: Int,
    /** NO_SERVICE: nothing goes there then, or walking is as quick. */
    val status: Status,
    /** Door to door, the middle of leaving at any minute around the usual one. */
    val totalS: Int = 0,
    val walkS: Int = 0,
    val waitS: Int = 0,
    val legs: List<TransitLeg> = emptyList(),
    val track: String = "",
    val better: BetterLeave? = null,
    /** Networks whose timetable could not be had. */
    val missing: Set<TransitNet> = emptySet(),
    /** Networks judged with an old timetable: the last day it was valid (ISO). */
    val expired: Map<TransitNet, String> = emptyMap(),
) {
    @Serializable
    enum class Status { OK, NO_SERVICE }
}

class TransitJob(val route: Route, val day: DayType, val leaveMinute: Int)

object TransitChecks {
    const val MAX_KEPT = 40
    private const val MIN_TRIPS = 3
    private const val ACTIVE_DAYS = 60
    /** Timetables change by season; the big files are not fetched more than weekly even for a new route. */
    private const val REFRESH_DAYS = 30
    private const val SOON_DAYS = 15
    const val MIN_GAP_DAYS = 7
    private const val DAY_MS = 86_400_000L
    private const val MIN_M = 1_000.0
    private const val MOVED_M = 200.0
    private const val HABIT_MOVED_MIN = 45
    /** Leaving is never to the minute: every minute this much around the usual one is tried. */
    private const val AROUND_MIN = 15
    private const val BETTER_S = 300

    private fun job(r: Route, now: Long, zone: ZoneId): TransitJob? {
        if (now - r.lastTripAt > ACTIVE_DAYS * DAY_MS) return null
        if (!MadridTransit.covers(r.from.lat, r.from.lon) || !MadridTransit.covers(r.to.lat, r.to.lon)) return null
        if (Geo.distanceM(r.from.lat, r.from.lon, r.to.lat, r.to.lon) < MIN_M) return null
        val timed = r.variants.flatMap { it.timed }.sortedByDescending { it.start }.take(12)
        if (timed.size < MIN_TRIPS) return null
        // The small hours belong to the evening before, as in the timetables.
        val leaves = timed.map {
            val z = Instant.ofEpochMilli(it.start).atZone(zone); val m = z.hour * 60 + z.minute
            if (m < 240) DayType.of(z.minusDays(1).dayOfWeek) to m + 1440 else DayType.of(z.dayOfWeek) to m
        }
        val day = leaves.groupingBy { it.first }.eachCount().maxBy { it.value }.key
        val minutes = leaves.filter { it.first == day }.map { it.second }.sorted()
        return TransitJob(r, day, minutes[minutes.size / 2])
    }

    /**
     * Routes to work out now; empty almost always, and then nothing is downloaded. When something is due, the
     * others soon to be are done with the same download. [lastLoadAt]: the last time everything was fetched.
     */
    fun due(routes: List<Route>, known: List<TransitCheck>, lastLoadAt: Long, now: Long, zone: ZoneId): List<TransitJob> {
        if (now - lastLoadAt in 0 until MIN_GAP_DAYS * DAY_MS) return emptyList()
        val byRoute = known.associateBy { it.routeKey }
        val jobs = routes.take(MAX_KEPT).mapNotNull { job(it, now, zone) }
        fun stale(j: TransitJob, days: Int): Boolean {
            val c = byRoute[j.route.key] ?: return true
            return now - c.at > days * DAY_MS || c.missing.isNotEmpty() || c.day != j.day || abs(c.leaveMinute - j.leaveMinute) > HABIT_MOVED_MIN ||
                Geo.distanceM(c.fromLat, c.fromLon, j.route.from.lat, j.route.from.lon) > MOVED_M || Geo.distanceM(c.toLat, c.toLon, j.route.to.lat, j.route.to.lon) > MOVED_M
        }
        return if (jobs.none { stale(it, REFRESH_DAYS) }) emptyList() else jobs.filter { stale(it, SOON_DAYS) }
    }

    /** The user's own walking pace (m/s), from their trips on foot. */
    fun pace(k: Knowledge): Double {
        val v = k.trips.filter { it.effectiveMode == Mode.WALK && !it.excluded && it.distanceM > 400 && it.durationS - it.stopsS > 240 }
            .takeLast(40).map { it.distanceM.toDouble() / (it.durationS - it.stopsS) }.sorted()
        return if (v.size < 3) 1.25 else v[v.size / 2].coerceIn(0.9, 1.6)
    }

    /**
     * Works out [jobs]. Timetables are read once per kind of day; [read] feeds a builder with every network it
     * has and returns those it lacks. [mayGoOn] is asked between routes.
     */
    fun check(jobs: List<TransitJob>, paceMps: Double, now: Long, today: LocalDate, mayGoOn: () -> Boolean = { true }, read: (TimetableBuilder) -> Set<TransitNet>): List<TransitCheck> {
        val out = ArrayList<TransitCheck>()
        for ((day, some) in jobs.groupBy { it.day }) {
            // Routes at far apart hours are read apart, so only a few hours of the city are ever in memory.
            for (group in byHours(some)) {
                if (!mayGoOn()) return out
                val b = TimetableBuilder(day, (group.first().leaveMinute - AROUND_MIN) * 60, (group.last().leaveMinute + AROUND_MIN) * 60 + JourneyPlanner.MAX_JOURNEY_S, today)
                val missing = read(b)
                val table = b.build()
                val planner = JourneyPlanner(table, paceMps)
                for (j in group) { if (!mayGoOn()) return out; out += one(j, table, planner, paceMps, now, missing) }
            }
        }
        return out
    }

    private fun byHours(jobs: List<TransitJob>): List<List<TransitJob>> {
        val out = ArrayList<MutableList<TransitJob>>()
        for (j in jobs.sortedBy { it.leaveMinute }) {
            val g = out.lastOrNull()
            if (g != null && j.leaveMinute - g.first().leaveMinute <= 120) g += j else out += mutableListOf(j)
        }
        return out
    }

    private fun one(j: TransitJob, t: Timetable, p: JourneyPlanner, paceMps: Double, now: Long, missing: Set<TransitNet>): TransitCheck {
        val a = j.route.from; val b = j.route.to
        val base = TransitCheck(j.route.key, now, a.lat, a.lon, b.lat, b.lon, j.day, j.leaveMinute, TransitCheck.Status.NO_SERVICE, missing = missing)
        val onFootS = walkM(a.lat, a.lon, b.lat, b.lon) / paceMps
        val tries = (-AROUND_MIN..AROUND_MIN).mapNotNull { d -> p.plan(a.lat, a.lon, b.lat, b.lon, (j.leaveMinute + d) * 60)?.takeIf { it.totalS < onFootS } }
        if (tries.size <= AROUND_MIN) return base
        val total = tries.map { it.totalS }.sorted()[tries.size / 2]
        // The journey shown is an ordinary one: the lines used most of those minutes, at about the usual time.
        fun lines(x: Journey) = x.rides.map { t.tripNet[it.trip] to t.line[it.trip] }
        val shown = tries.groupBy(::lines).values.maxBy { it.size }.minBy { abs(it.totalS - total) }
        val usual = tries.minBy { abs(it.leave - j.leaveMinute * 60) }
        fun exact(x: Journey) = x.rides.none { t.repeated[it.trip] }
        val better = if (!exact(usual)) null else tries.filter { exact(it) && it.totalS <= usual.totalS - BETTER_S }
            .minByOrNull { abs(it.leave - usual.leave) }?.let { BetterLeave(it.leave / 60 % 1440, usual.totalS - it.totalS) }
        val pts = ArrayList<TrackPoint>()
        pts += TrackPoint(a.lat, a.lon, 0)
        for (r in shown.rides) for (s in r.path) pts += TrackPoint(t.stopLat[s], t.stopLon[s], 0)
        pts += TrackPoint(b.lat, b.lon, 0)
        val used = shown.rides.map { t.tripNet[it.trip] }.toSet()
        return base.copy(
            status = TransitCheck.Status.OK, totalS = total, walkS = shown.walkS,
            waitS = (shown.totalS - shown.walkS - shown.rides.sumOf { it.arr - it.dep }).coerceAtLeast(0),
            legs = shown.rides.map { TransitLeg(t.tripNet[it.trip], t.line[it.trip], t.stopName[it.from], t.stopName[it.to], it.halts, it.arr - it.dep) },
            track = TrackCodec.encode(pts), better = better, expired = t.expired.filterKeys { it in used }.mapValues { it.value.toString() },
        )
    }

    fun keep(checks: List<TransitCheck>, routes: Set<String>): List<TransitCheck> =
        checks.filter { it.routeKey in routes }.sortedByDescending { it.at }.distinctBy { it.routeKey }.take(MAX_KEPT)
}

/** Public transport by the timetable, next to what the user really does. */
data class TransitAdvice(
    val route: Route,
    /** The way usually taken lately, whatever the mode. */
    val own: Variant,
    val ownS: Int,
    val check: TransitCheck,
    /** The user already travels this way: their real times decide, not the timetable. */
    val tried: Boolean,
    /** Seconds it would save, when it is worth saying; null otherwise. */
    val savedS: Int?,
) {
    companion object {
        fun of(route: Route, check: TransitCheck?): TransitAdvice? {
            if (check == null || check.status != TransitCheck.Status.OK) return null
            val lately = route.variants.flatMap { v -> v.timed.map { v to it } }.sortedByDescending { it.second.start }.take(8)
            val key = lately.groupingBy { it.first.key }.eachCount().maxByOrNull { it.value }?.key ?: return null
            val own = route.variants.first { it.key == key }
            val times = own.timed.map { it.durationS }.sorted()
            val ownS = times[times.size / 2]
            val line = TrackCodec.decode(check.track)
            val tried = route.variants.filter { it.mode == Mode.TRANSIT }.any { v ->
                v.trips.sortedByDescending { it.start }.take(4).any { t ->
                    val real = TrackCodec.decode(t.track)
                    Corridor(real, 300.0).share(line) >= 0.8 && Corridor(line, 300.0).share(real) >= 0.8
                }
            }
            // Timetables know nothing of delays: a small win on paper is none.
            val saved = ownS - check.totalS
            return TransitAdvice(route, own, ownS, check, tried, saved.takeIf { !tried && check.missing.isEmpty() && it >= maxOf(240, ownS * 15 / 100) })
        }
    }
}
