package es.makensi.hdyn.core.detect

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.places.Places
import java.time.ZoneId

/** The raw fixes and activities of the trip in progress. The app's is an append-only file. */
interface Journal {
    fun append(f: Fix)
    fun append(a: ActivityEvent)
    fun fixes(): List<Fix>
    fun activities(): List<ActivityEvent>
    /** On a departure or a cancelled trip by the engine; after a trip by its caller, once the trip is on disk. */
    fun clear()
}

class MemoryJournal : Journal {
    private val f = ArrayList<Fix>()
    private val a = ArrayList<ActivityEvent>()
    override fun append(f: Fix) { this.f += f }
    override fun append(a: ActivityEvent) { this.a += a }
    override fun fixes(): List<Fix> = f.toList()
    override fun activities(): List<ActivityEvent> = a.toList()
    override fun clear() { f.clear(); a.clear() }
}

data class EngineOut(
    val state: DetectorState,
    val knowledge: Knowledge,
    val events: List<DetectorEvent>,
    val trip: Trip? = null,
)

/**
 * Detector + journal + builder + knowledge: the one path every position takes, on the phone
 * and in the simulator alike.
 */
/**
 * Path length of trusted fixes, in hops: from one fix to the next that is farther than both fixes' doubt can explain.
 * Jitter never gets that far, and steps shorter than the doubt (a runner's, every 5 s) add up instead of counting
 * nothing: until 0.1.17 each step lost the doubt, and a whole run could measure 0 m. Cuts corners, so a little short.
 */
fun pathLengthM(fixes: List<Fix>): Double {
    val good = fixes.filter { it.accM <= TripDetector.HOP_MAX_ACC_M }.sortedBy { it.t }
    var from = good.firstOrNull() ?: return 0.0
    var sum = 0.0
    for (f in good) {
        val d = Geo.distanceM(from.lat, from.lon, f.lat, f.lon)
        if (d <= maxOf(TripDetector.HOP_MIN_M, TripDetector.HOP_DOUBTS * (from.accM + f.accM))) continue
        sum += d; from = f
    }
    return sum
}

/** Loops shorter than this (out and back) are not kept. */
const val LOOP_MIN_PATH_M = 500.0

class Engine(
    private val journal: Journal,
    private val zone: () -> ZoneId,
    private val stops: () -> StopLookup = { StopLookup.NONE },
) {
    constructor(journal: Journal, zone: ZoneId) : this(journal, { zone })

    fun onFix(s: DetectorState, k: Knowledge, fix: Fix): EngineOut {
        val wasMoving = s.phase == Phase.MOVING
        if (wasMoving) journal.append(fix)
        val step = TripDetector.onFix(s, fix) { lat, lon -> Places.knownPlaceAt(k.places, lat, lon) }
        return handle(s, step, k, startingFix = fix.takeIf { !wasMoving })
    }

    fun onActivity(s: DetectorState, e: ActivityEvent): DetectorState {
        if (s.phase == Phase.MOVING && e.enter) journal.append(e)
        return TripDetector.onActivity(s, e)
    }

    fun onTick(s: DetectorState, k: Knowledge, now: Long): EngineOut = handle(s, TripDetector.onTick(s, now), k, null)

    /** What a trip thrown away looked like, for the log: no positions. */
    private fun measured(trip: OpenTrip): String {
        val f = journal.fixes()
        val acc = f.map { it.accM }.sorted()
        val far = f.maxOfOrNull { Geo.distanceM(trip.fromLat, trip.fromLon, it.lat, it.lon) } ?: 0.0
        return "path=${pathLengthM(f).toInt()}m far=${far.toInt()}m fixes=${f.size} acc=${acc.getOrNull(acc.size / 2)?.toInt()}/${acc.getOrNull(acc.size * 9 / 10)?.toInt()}m " +
            "ran=${journal.activities().any { it.activity == Activity.RUNNING }}"
    }

    private fun handle(before: DetectorState, step: Step, k0: Knowledge, startingFix: Fix?): EngineOut {
        var k = k0
        var trip: Trip? = null
        val events = step.events.map { e ->
            // A loop counts only if it really went somewhere: a lap of the house is not a walk.
            when {
                e is DetectorEvent.Ended && e.loop && pathLengthM(journal.fixes()) < LOOP_MIN_PATH_M -> DetectorEvent.Cancelled("wander", measured(e.trip))
                e is DetectorEvent.Cancelled && before.trip != null -> e.copy(detail = measured(before.trip))
                else -> e
            }
        }
        for (e in events) when (e) {
            is DetectorEvent.Started -> {
                journal.clear()
                before.lastActivity?.let { if (it.t >= e.start - 10 * 60_000) journal.append(it) }
                startingFix?.let(journal::append)
            }
            is DetectorEvent.Ended -> {
                val t = TripBuilder.build(
                    id = "t" + e.trip.start.toString(36), trip0 = e.trip, end = e.end, toLat = e.toLat, toLon = e.toLon,
                    fixes = journal.fixes(), activities = journal.activities(), stops = stops(), timedOut = e.timedOut,
                )
                k = KnowledgeOps.addTrip(k, t, zone())
                trip = k.trips.lastOrNull()
                // The journal stays: only whoever keeps the knowledge knows when the trip is safe ([Journal.clear]).
            }
            is DetectorEvent.Cancelled -> journal.clear()
            is DetectorEvent.StayChanged -> Unit
        }
        return EngineOut(step.state, k, events, trip)
    }
}
