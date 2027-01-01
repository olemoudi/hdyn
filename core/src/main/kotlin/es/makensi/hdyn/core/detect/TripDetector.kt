package es.makensi.hdyn.core.detect

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

/**
 * Where the phone is staying, as far as the detector knows. [since] is when it arrived,
 * [lastSeen] the last fix that put it there: the latest moment a departure can be dated from.
 */
@Serializable
data class StayAnchor(
    val lat: Double,
    val lon: Double,
    val since: Long,
    val lastSeen: Long,
    /** Found without a trip ending there (first fix ever, after a reboot): its [since] is unknown. */
    val provisional: Boolean = false,
)

@Serializable
data class OpenTrip(
    val start: Long,
    val startUncertaintyS: Int,
    val fromLat: Double,
    val fromLon: Double,
    /** Last time the phone was seen at the place left: the earliest the departure can be. */
    val seenAt: Long? = null,
)

@Serializable
enum class Phase { UNKNOWN, STAYING, MOVING }

/** The whole detector state: small, serialised after every step so a process death loses nothing. */
@Serializable
data class DetectorState(
    val phase: Phase = Phase.UNKNOWN,
    val stay: StayAnchor? = null,
    val trip: OpenTrip? = null,
    /** Latest "started moving" activity seen while staying; dates a departure better than any fix. */
    val motionHintAt: Long? = null,
    /** The last ~20 minutes of fixes while moving: enough to find a stay, small enough to rewrite. */
    val recent: List<Fix> = emptyList(),
    val lastFixAt: Long? = null,
    /** The latest activity entered: given to the trip builder with the trip's own. */
    val lastActivity: ActivityEvent? = null,
    /** While staying: when the run under way began, brief halts included; null if not running. */
    val runSince: Long? = null,
    /** While moving: the last moment the phone was still saying "running". */
    val ranAt: Long? = null,
)

sealed interface DetectorEvent {
    data class Started(val start: Long, val uncertaintyS: Int) : DetectorEvent
    data class Ended(
        val trip: OpenTrip,
        val end: Long,
        val toLat: Double,
        val toLon: Double,
        /** No fix for too long: the end is the last fix, not an observed arrival. */
        val timedOut: Boolean = false,
        /** It came back where it left (a walk, a run, an errand round the block). */
        val loop: Boolean = false,
    ) : DetectorEvent
    data class Cancelled(val why: String, /** What was measured, for the log. */ val detail: String = "") : DetectorEvent
    /** The stay the phone is at changed: re-arm the geofence around it. */
    data class StayChanged(val lat: Double, val lon: Double) : DetectorEvent
}

data class Step(val state: DetectorState, val events: List<DetectorEvent> = emptyList())

/**
 * Departure and arrival from a stream of fixes. Pure: no clock, no Android. Both ends of a
 * trip are dated backwards (the departure to the last time the phone was seen at its stay or
 * the activity that said it started moving; the arrival to the first fix of the stay that
 * ended it), so how long the detector waits to be sure never changes a measured duration.
 */
object TripDetector {
    /** Worse fixes are not trusted for anything. */
    const val MAX_ACC_M = 150f
    /** Inside this of a stay (plus up to 50 m of the fix's own doubt) the phone is still there. */
    const val STAY_RADIUS_M = 100.0
    /** A departure needs the fix to be this far from the stay, after taking its accuracy off. */
    const val LEAVE_M = 150.0
    /** Staying this long ends a trip at a known place / anywhere else (a bus stop, a jam are shorter). */
    const val DWELL_KNOWN_MS = 3 * 60_000L
    const val DWELL_UNKNOWN_MS = 5 * 60_000L
    /** Arriving closer than this to where it left is a wander, not a trip. */
    const val MIN_DISPLACEMENT_M = 250.0
    const val MIN_TRIP_MS = 90_000L
    /** No fix for this long while moving ends the trip at the last one. */
    const val SILENCE_MS = 30 * 60_000L
    const val MAX_TRIP_MS = 8 * 3_600_000L
    const val RECENT_WINDOW_MS = 20 * 60_000L
    /**
     * A motion hint older than this is forgotten. Long, because a skipped probe (back-off) leaves the
     * geofence to notice the departure, minutes later; a STILL in between clears the hint anyway.
     */
    const val HINT_MAX_AGE_MS = 60 * 60_000L
    const val CLOCK_SLACK_MS = 2 * 60_000L
    private const val WALK_MPS = 1.4
    /** The fastest a departure can be assumed to have travelled when dating it (motorway). */
    private const val FAST_MPS = 30.0
    /** Mean speed, net of fix doubt, below which a run of fixes is standing still. */
    const val STAY_MAX_MPS = 0.35
    /** Fixes this far apart, and this many times their joint doubt, are movement and not jitter ([pathLengthM]). */
    const val HOP_MIN_M = 25.0
    const val HOP_DOUBTS = 1.5
    const val HOP_MAX_ACC_M = 100f
    /** "Still" for less than this between two "running" is a kerb or a slip of the sensor: the same run. */
    const val RUN_PAUSE_MS = 60_000L
    /** Stopping this soon after running is a runner's stop (the phone takes its time to say so). */
    const val RUN_REST_MS = 3 * 60_000L
    /** A run seen at the stay this long after it began was still round the corner; later, it is another story. */
    const val RUN_NEAR_MS = 10 * 60_000L
    /** Nobody runs longer without the phone saying anything else: then it is stuck. */
    private const val RUN_MAX_MS = 2 * 3_600_000L

    /** The phone says running, and no departure has been seen yet. */
    fun runningAtStay(s: DetectorState, now: Long): Boolean =
        s.phase == Phase.STAYING && s.lastActivity?.activity == Activity.RUNNING && now - s.lastActivity.t in -CLOCK_SLACK_MS..RUN_MAX_MS

    fun onActivity(s: DetectorState, e: ActivityEvent): DetectorState {
        if (!e.enter) return s
        val withLast = s.copy(lastActivity = e)
        if (s.phase == Phase.MOVING) {
            val ran = e.activity == Activity.RUNNING || s.lastActivity?.activity == Activity.RUNNING
            return if (ran) withLast.copy(ranAt = e.t) else withLast
        }
        // Still again (pottering about at home, then sitting down): that motion was no departure.
        // A run is kept for a moment: the phone says "still" at every kerb, for seconds.
        if (e.activity == Activity.STILL) return withLast.copy(motionHintAt = null)
        val last = s.lastActivity
        val halted = last?.activity == Activity.STILL
        val runSince = when {
            e.activity == Activity.RUNNING -> s.runSince?.takeIf { !halted || e.t - last!!.t <= RUN_PAUSE_MS } ?: e.t
            halted -> null
            else -> s.runSince
        }
        // The first motion since standing still dates a departure: walking out, then the car.
        return withLast.copy(motionHintAt = s.motionHintAt ?: e.t, runSince = runSince)
    }

    /**
     * [knownPlaceAt] says whether a position belongs to a place HDYN already knows: arriving
     * there ends a trip sooner.
     */
    fun onFix(s: DetectorState, fix: Fix, knownPlaceAt: (Double, Double) -> Boolean = { _, _ -> false }): Step {
        if (fix.accM > MAX_ACC_M) return Step(s)
        if (s.lastFixAt != null && fix.t <= s.lastFixAt - 60_000) return Step(s) // stale, out of order
        val state = s.copy(lastFixAt = max(fix.t, s.lastFixAt ?: 0))
        return when (state.phase) {
            Phase.UNKNOWN -> {
                val stay = StayAnchor(fix.lat, fix.lon, fix.t, fix.t, provisional = true)
                Step(state.copy(phase = Phase.STAYING, stay = stay), listOf(DetectorEvent.StayChanged(fix.lat, fix.lon)))
            }
            Phase.STAYING -> staying(state, fix)
            Phase.MOVING -> moving(state, fix, knownPlaceAt)
        }
    }

    /**
     * The phone's clock ran ahead and was put right: what was dated in that future would make every later fix look
     * stale until the hour came round. Call with a [now] that a fresh fix agrees with.
     */
    fun clockPutBack(s: DetectorState, now: Long): DetectorState {
        if ((s.lastFixAt ?: 0) <= now + CLOCK_SLACK_MS) return s
        // A trip timed by two clocks has no duration worth keeping.
        if (s.phase == Phase.MOVING) return DetectorState()
        return s.copy(
            lastFixAt = now, motionHintAt = null, lastActivity = null, runSince = null,
            stay = s.stay?.let { it.copy(since = min(it.since, now), lastSeen = min(it.lastSeen, now)) },
        )
    }

    /** Called by the app's watchdog: ends a trip whose fixes stopped coming. */
    fun onTick(s: DetectorState, now: Long): Step {
        if (s.phase != Phase.MOVING) return Step(s)
        val trip = s.trip ?: return Step(s.copy(phase = Phase.UNKNOWN))
        val last = s.recent.lastOrNull()
        if (now - trip.start > MAX_TRIP_MS) return endAtLast(s, trip, last, now)
        if (last != null && now - last.t > SILENCE_MS) return endAtLast(s, trip, last, now)
        if (last == null && now - trip.start > SILENCE_MS) return endAtLast(s, trip, null, now)
        return Step(s)
    }

    private fun endAtLast(s: DetectorState, trip: OpenTrip, last: Fix?, now: Long): Step {
        if (last == null) {
            return Step(s.copy(phase = Phase.UNKNOWN, trip = null, recent = emptyList()), listOf(DetectorEvent.Cancelled("silence")))
        }
        val disp = Geo.distanceM(trip.fromLat, trip.fromLon, last.lat, last.lon)
        val stay = StayAnchor(last.lat, last.lon, last.t, last.t, provisional = true)
        val next = s.copy(phase = Phase.STAYING, stay = stay, trip = null, recent = emptyList(), motionHintAt = null, ranAt = null)
        val events = if (disp < MIN_DISPLACEMENT_M || last.t - trip.start < MIN_TRIP_MS) {
            listOf(DetectorEvent.Cancelled("silence_short"))
        } else {
            listOf(DetectorEvent.Ended(trip, last.t, last.lat, last.lon, timedOut = true))
        }
        return Step(next, events + DetectorEvent.StayChanged(last.lat, last.lon))
    }

    private fun staying(s: DetectorState, fix: Fix): Step {
        val stay = s.stay ?: return Step(s.copy(phase = Phase.UNKNOWN))
        val d = Geo.distanceM(stay.lat, stay.lon, fix.lat, fix.lon)
        val doubt = min(fix.accM.toDouble(), 50.0)
        val hint = s.motionHintAt?.takeIf { fix.t - it <= HINT_MAX_AGE_MS }
        if (d <= STAY_RADIUS_M + doubt) {
            // Still here. A good fix nudges the stay's centre (bounded so a slow walk cannot drag it).
            val w = if (fix.accM <= 30f && d < STAY_RADIUS_M / 2) 0.1 else 0.0
            val moved = stay.copy(
                lat = stay.lat + (fix.lat - stay.lat) * w,
                lon = stay.lon + (fix.lon - stay.lon) * w,
                lastSeen = max(stay.lastSeen, fix.t),
            )
            return Step(s.copy(stay = moved, motionHintAt = hint))
        }
        if (d - fix.accM <= LEAVE_M) return Step(s.copy(motionHintAt = hint)) // in doubt: wait for a clearer fix
        // Departed. Date it as late as the evidence allows: the last time seen there, or the
        // activity that said "moving" if it came after that.
        val lastSeen = stay.lastSeen
        val travelled = d / max(WALK_MPS, (fix.speedMps ?: 0f).toDouble())
        val start: Long
        val uncertaintyS: Int
        // Running round the corner is the run already, so a fix near the stay does not put its beginning off.
        val run = s.runSince?.takeIf { it <= fix.t && it >= lastSeen - RUN_NEAR_MS && fix.t - it <= HINT_MAX_AGE_MS &&
            (s.lastActivity?.activity != Activity.STILL || fix.t - s.lastActivity.t <= RUN_PAUSE_MS) }
        if (run != null) {
            start = max(min(run, hint ?: run), stay.since)
            uncertaintyS = 60
        } else if (hint != null && hint >= lastSeen - 60_000 && hint <= fix.t) {
            start = max(hint, lastSeen)
            uncertaintyS = 60
        } else {
            start = max(lastSeen, fix.t - (travelled * 1000).toLong())
            // It left somewhere between the last sighting and the latest moment that still lets
            // even a fast vehicle cover the distance: that span is the doubt.
            val latest = max(lastSeen, fix.t - (d / FAST_MPS * 1000).toLong())
            uncertaintyS = ((latest - lastSeen) / 1000).toInt()
        }
        val trip = OpenTrip(start, uncertaintyS, stay.lat, stay.lon, seenAt = lastSeen)
        return Step(
            s.copy(phase = Phase.MOVING, trip = trip, recent = listOf(fix), motionHintAt = null, runSince = null, ranAt = run?.let { fix.t }),
            listOf(DetectorEvent.Started(start, uncertaintyS)),
        )
    }

    private fun moving(s: DetectorState, fix: Fix, knownPlaceAt: (Double, Double) -> Boolean): Step {
        val trip = s.trip ?: return Step(s.copy(phase = Phase.UNKNOWN))
        val recent = (s.recent + fix).filter { fix.t - it.t <= RECENT_WINDOW_MS }
        val next = s.copy(recent = recent)
        val stay = trailingStay(recent, running = s.lastActivity?.activity == Activity.RUNNING) ?: return checkLimits(next, trip, fix)
        // A runner who stops by a known place is having a rest more often than arriving: no sooner than anywhere else.
        val ran = s.lastActivity?.activity == Activity.RUNNING || (s.ranAt != null && stay.since - s.ranAt <= RUN_REST_MS)
        val needed = if (!ran && knownPlaceAt(stay.lat, stay.lon)) DWELL_KNOWN_MS else DWELL_UNKNOWN_MS
        if (stay.lastSeen - stay.since < needed) return checkLimits(next, trip, fix)
        val end = stay.since
        val disp = Geo.distanceM(trip.fromLat, trip.fromLon, stay.lat, stay.lon)
        val anchor = stay.copy(provisional = false)
        val settled = next.copy(phase = Phase.STAYING, stay = anchor, trip = null, recent = emptyList(), motionHintAt = null, ranAt = null)
        val ev = when {
            end - trip.start < MIN_TRIP_MS -> DetectorEvent.Cancelled("short")
            // Back where it started: kept as a loop if it went far enough (the engine measures the path).
            disp < MIN_DISPLACEMENT_M -> DetectorEvent.Ended(trip, end, stay.lat, stay.lon, loop = true)
            else -> DetectorEvent.Ended(trip, end, stay.lat, stay.lon)
        }
        return Step(settled, listOf(ev, DetectorEvent.StayChanged(stay.lat, stay.lon)))
    }

    private fun checkLimits(s: DetectorState, trip: OpenTrip, fix: Fix): Step =
        if (fix.t - trip.start > MAX_TRIP_MS) endAtLast(s, trip, fix, fix.t) else Step(s)

    /**
     * The longest run of trusted fixes at the end of [recent] that all lie within the stay
     * radius of their own centre; null if fewer than two. Its arrival ([StayAnchor.since]) is
     * the first fix of the run already close to the centre, so a slow approach is not counted
     * as staying. While the phone says [running], laps of a track or a square also fit in the radius, in
     * steps shorter than the fixes' doubt: hops tell them from standing ([pathLengthM]).
     */
    internal fun trailingStay(recent: List<Fix>, running: Boolean = false): StayAnchor? {
        val good = recent.filter { it.accM <= 100f }
        if (good.size < 2) return null
        var bestStart = -1
        var sumLat = 0.0; var sumLon = 0.0
        for (k in good.indices.reversed()) {
            sumLat += good[k].lat; sumLon += good[k].lon
            val n = good.size - k
            val cLat = sumLat / n; val cLon = sumLon / n
            val fits = (k until good.size).all {
                Geo.distanceM(cLat, cLon, good[it].lat, good[it].lon) <= STAY_RADIUS_M + min(good[it].accM.toDouble(), 30.0)
            }
            if (!fits) break
            bestStart = k
        }
        if (bestStart < 0 || bestStart >= good.size - 1) return null
        var run = good.subList(bestStart, good.size)
        // Inside the radius is not enough: a slow walk that turns round spends minutes in it.
        // Standing means the fixes barely move once their own doubt is taken off.
        while (run.size >= 2 && (drift(run) > STAY_MAX_MPS || (running && hopSpeed(run) > STAY_MAX_MPS))) run = run.subList(1, run.size)
        if (run.size < 2) return null
        val cLat = run.sumOf { it.lat } / run.size
        val cLon = run.sumOf { it.lon } / run.size
        val arrival = run.firstOrNull { Geo.distanceM(cLat, cLon, it.lat, it.lon) <= max(40.0, it.accM.toDouble()) } ?: run.first()
        return StayAnchor(cLat, cLon, arrival.t, run.last().t)
    }

    private fun hopSpeed(run: List<Fix>): Double {
        val span = (run.last().t - run.first().t) / 1000.0
        return if (span <= 0) 0.0 else pathLengthM(run) / span
    }

    /** Mean speed over a run of fixes, each step's distance less the two fixes' mean accuracy. */
    internal fun drift(run: List<Fix>): Double {
        val span = (run.last().t - run.first().t) / 1000.0
        if (span <= 0) return 0.0
        var d = 0.0
        for (i in 1 until run.size) {
            val a = run[i - 1]; val b = run[i]
            d += max(0.0, Geo.distanceM(a.lat, a.lon, b.lat, b.lon) - (a.accM + b.accM) / 2.0)
        }
        return d / span
    }
}
