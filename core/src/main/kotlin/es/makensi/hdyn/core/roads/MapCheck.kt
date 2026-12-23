package es.makensi.hdyn.core.roads

import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.Simplify
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import kotlinx.serialization.Serializable

/** A way the map proposes: length, time without traffic, and its line (under ~1 KB). */
@Serializable
data class MapWay(val meters: Int, val modelS: Int, val track: String)

/**
 * What the map says about one route: all that is kept once the streets are deleted. Derived data: not in the
 * backup, recomputed when missing.
 */
@Serializable
data class MapCheck(
    val routeKey: String,
    /** The user's way it was compared with. */
    val variantKey: String,
    val at: Long,
    val fromLat: Double,
    val fromLon: Double,
    val toLat: Double,
    val toLon: Double,
    val status: Status,
    /** The user's way laid on the streets: length, time without traffic, and the time it really takes. */
    val ownM: Int = 0,
    val ownModelS: Int = 0,
    val ownRealS: Int = 0,
    val ownTrack: String = "",
    val fastest: MapWay? = null,
    val shortest: MapWay? = null,
) {
    /** TOO_FAR: not worth the download. NO_MATCH: the user's track does not fit the map's streets. */
    @Serializable
    enum class Status { OK, TOO_FAR, NO_MATCH }
}

/** A route to look up on the map. */
class MapJob(val route: Route, val variant: Variant, val track: List<TrackPoint>, val realS: Int) {
    val tiles: Set<RoadTile>? by lazy { RoadPlan.tiles(variant.mode, track) }
}

object MapChecks {
    const val MAX_KEPT = 40
    private const val MIN_TRIPS = 3
    private const val ACTIVE_DAYS = 60
    /** Streets change little; a route is looked up again twice a year, or a month later if the habit changed. */
    private const val REFRESH_DAYS = 180
    private const val HABIT_CHANGE_DAYS = 30
    private const val MOVED_M = 200.0
    private const val DAY_MS = 86_400_000L
    private val MODES = setOf(Mode.CAR, Mode.BIKE, Mode.WALK)

    /** The way usually taken lately, among those a road map can judge. */
    private fun usual(r: Route): Variant? {
        val lately = r.variants.filter { it.mode in MODES }.flatMap { v -> v.timed.map { v to it } }.sortedByDescending { it.second.start }.take(8)
        val key = lately.groupingBy { it.first.key }.eachCount().maxByOrNull { it.value }?.key ?: return null
        return r.variants.first { it.key == key }
    }

    /** Routes to look up now, the most travelled first. Empty almost always: then nothing is downloaded. */
    fun due(routes: List<Route>, known: List<MapCheck>, now: Long): List<MapJob> {
        val byRoute = known.associateBy { it.routeKey }
        return routes.take(MAX_KEPT).mapNotNull { r ->
            if (now - r.lastTripAt > ACTIVE_DAYS * DAY_MS) return@mapNotNull null
            val v = usual(r)?.takeIf { it.timed.size >= MIN_TRIPS } ?: return@mapNotNull null
            val c = byRoute[r.key]
            if (c != null) {
                val age = now - c.at
                val moved = Geo.distanceM(c.fromLat, c.fromLon, r.from.lat, r.from.lon) > MOVED_M || Geo.distanceM(c.toLat, c.toLon, r.to.lat, r.to.lon) > MOVED_M
                val stale = age > REFRESH_DAYS * DAY_MS || moved || (c.variantKey != v.key && age > HABIT_CHANGE_DAYS * DAY_MS)
                if (!stale) return@mapNotNull null
            }
            job(r, v)
        }
    }

    private fun job(r: Route, v: Variant): MapJob? {
        val real = v.timed.map { it to movingS(it) }.filter { it.second > 0 }.sortedBy { it.second }
        if (real.isEmpty()) return null
        val medianS = real[real.size / 2].second
        // The most ordinary recent trip stands for the way: a fine track, no errands on the way.
        val typical = real.map { it.first }.filter { it.detail == 0 && it.track.isNotEmpty() }
            .minWithOrNull(compareBy<Trip> { it.stops.count { s -> s.visit } }.thenBy { kotlin.math.abs(movingS(it) - medianS) }) ?: return null
        val track = moving(typical)
        return if (track.size < 2) null else MapJob(r, v, track, medianS)
    }

    /** The driven part of a car trip (parking to parking); the whole of a walk or a ride. */
    private fun moving(t: Trip): List<TrackPoint> {
        val pts = TrackCodec.decode(t.track)
        if (t.effectiveMode != Mode.CAR) return pts
        val driven = t.legs.filter { it.isVehicle }
        if (driven.isEmpty()) return pts
        return pts.filter { it.tS in driven.first().fromS..driven.last().toS }
    }

    private fun movingS(t: Trip): Int {
        val driven = if (t.effectiveMode == Mode.CAR) t.legs.filter { it.isVehicle } else emptyList()
        return (if (driven.isEmpty()) t.durationS else driven.last().toS - driven.first().fromS) - t.stopsS
    }

    /** Looks a job up; [graph] is null when the route is too far. */
    fun check(job: MapJob, graph: RoadGraph?, now: Long): MapCheck {
        val r = job.route
        val base = MapCheck(r.key, job.variant.key, now, r.from.lat, r.from.lon, r.to.lat, r.to.lon, MapCheck.Status.TOO_FAR)
        if (graph == null) return base
        val own = graph.follow(job.track) ?: return base.copy(status = MapCheck.Status.NO_MATCH)
        val a = job.track.first(); val b = job.track.last()
        fun RoadPath.way() = MapWay(meters.toInt(), seconds.toInt(), line(this))
        return base.copy(
            status = MapCheck.Status.OK, ownM = own.meters.toInt(), ownModelS = own.seconds.toInt(), ownRealS = job.realS, ownTrack = line(own),
            fastest = graph.fastest(a, b)?.way(), shortest = graph.shortest(a, b)?.way(),
        )
    }

    private fun line(p: RoadPath) = TrackCodec.encode(Simplify.douglasPeucker(p.points, 8.0))

    /** The newest check of each route still there; bounded for good. */
    fun keep(checks: List<MapCheck>, routes: Set<String>): List<MapCheck> =
        checks.filter { it.routeKey in routes }.sortedByDescending { it.at }.distinctBy { it.routeKey }.take(MAX_KEPT)
}

/** The map's answer for a route, next to what the user really does. */
data class MapAdvice(
    val route: Route,
    val own: Variant,
    val check: MapCheck,
    /** Faster on the map; null when nothing is worth saying. */
    val best: Proposal?,
) {
    data class Proposal(
        val way: MapWay,
        /** Estimated from the user's own pace on the way they take, not from the map's free roads. */
        val savedS: Int,
        val savedM: Int,
        /** Chosen for its length: about as long in time, clearly shorter. */
        val byDistance: Boolean,
    )

    companion object {
        /** This much of a proposal on a way already travelled means it was tried: real times decide, not the map. */
        private const val TRIED_SHARE = 0.85
        private const val TRIED_M = 60.0

        fun of(route: Route, check: MapCheck?): MapAdvice? {
            if (check == null || check.status != MapCheck.Status.OK || check.ownModelS <= 0) return null
            val own = route.variants.firstOrNull { it.key == check.variantKey } ?: return null
            // Traffic, lights and the driver: how much longer the known way takes than the empty map says.
            val pace = (check.ownRealS.toDouble() / check.ownModelS).coerceIn(0.7, 2.5)
            fun proposal(w: MapWay, byDistance: Boolean) =
                Proposal(w, ((check.ownModelS - w.modelS) * pace).toInt(), check.ownM - w.meters, byDistance)
            val fast = check.fastest?.let { proposal(it, false) }?.takeIf {
                it.savedS >= (if (own.mode == Mode.WALK) 60 else 120) && it.savedS >= check.ownRealS * 0.08
            }
            val short = check.shortest?.let { proposal(it, true) }?.takeIf {
                it.savedM >= (if (own.mode == Mode.WALK) 150 else 500) && it.savedM >= check.ownM * 0.12 && it.savedS >= -60
            }
            return MapAdvice(route, own, check, listOfNotNull(fast, short).firstOrNull { !tried(route, own.mode, it.way) })
        }

        private fun tried(r: Route, mode: Mode, w: MapWay): Boolean {
            val line = TrackCodec.decode(w.track)
            return r.variants.filter { it.mode == mode }.any { v ->
                v.trips.sortedByDescending { it.start }.take(4).any { Corridor(TrackCodec.decode(it.track), TRIED_M).share(line) >= TRIED_SHARE }
            }
        }
    }
}
