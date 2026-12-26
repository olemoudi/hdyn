package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.model.TrialOutcome
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.roads.Corridor
import java.time.ZoneId

/**
 * Trying another way on purpose: the only way to learn about one the user does not take. A trial counts the timed
 * trips made that way since it began and compares them with the usual ones; nothing to start or stop on the road.
 */
object Trials {
    const val TARGET = 5
    const val MAX_DAYS = 90
    const val MAX_KEPT = 50
    private const val MIN_USUAL = 5
    private const val MAX_USUAL = 40
    private const val DAY_MS = 86_400_000L
    /** One question asked once, so less proof is needed than for something found by searching. */
    const val SURE_Z = 2.3

    data class Progress(val tries: List<Trip>, val usual: List<Trip>)

    fun active(k: Knowledge, r: Route): Trial? = k.trials.lastOrNull { it.endedAt == null && it.from == r.from.id && it.to == r.to.id }

    /** Starts [t]; another one going on for the same route is dropped. */
    fun start(k: Knowledge, t: Trial): Knowledge = k.copy(
        trials = (k.trials.map { if (it.endedAt == null && it.from == t.from && it.to == t.to) end(it, t.startedAt) else it } + t).takeLast(MAX_KEPT),
    )

    fun drop(k: Knowledge, id: String, now: Long): Knowledge =
        k.copy(trials = k.trials.map { if (it.id == id && it.endedAt == null) end(it, now) else it })

    private fun end(t: Trial, now: Long) = t.copy(endedAt = now, outcome = TrialOutcome.DROPPED)

    fun progress(t: Trial, r: Route): Progress {
        val that = thatWay(t, r)
        val timed = r.variants.flatMap { v -> v.timed.map { v to it } }
        val others = timed.filter { it.second.id !in that }.sortedByDescending { it.second.start }
        // The usual way: the one most taken lately among the rest.
        val key = others.take(8).groupingBy { it.first.key }.eachCount().maxByOrNull { it.value }?.key
        return Progress(
            tries = timed.map { it.second }.filter { it.id in that && (it.start >= t.startedAt || t.variantKey != null) },
            usual = others.filter { it.first.key == key }.map { it.second }.take(MAX_USUAL),
        )
    }

    /** Ids of the route's trips that went the way being tried. */
    private fun thatWay(t: Trial, r: Route): Set<String> {
        if (t.variantKey != null) return r.variants.firstOrNull { it.key == t.variantKey }?.trips.orEmpty().map { it.id }.toSet()
        val line = TrackCodec.decode(t.track)
        return r.trips.filter { it.start >= t.startedAt && Paths.family(it.effectiveMode) == t.mode && follows(t.mode, TrackCodec.decode(it.track), line) }
            .map { it.id }.toSet()
    }

    /** Streets are followed closely; a line on a timetable is only its stops, and metro trips are full of gaps. */
    private fun follows(mode: Mode, real: List<TrackPoint>, line: List<TrackPoint>): Boolean =
        if (mode == Mode.TRANSIT) Corridor(real, 300.0).share(line) >= 0.7 else Corridor(real, 60.0).share(line) >= 0.8

    /** Closes the trials that have their answer, or ran out of time. The same object when nothing changed. */
    fun settle(k: Knowledge, routes: List<Route>, zone: ZoneId, now: Long): Knowledge {
        if (k.trials.none { it.endedAt == null }) return k
        val next = k.trials.map { t ->
            if (t.endedAt != null) return@map t
            val r = routes.firstOrNull { it.from.id == t.from && it.to.id == t.to }
            r?.let { judge(t, it, zone, now) } ?: if (now - t.startedAt > MAX_DAYS * DAY_MS) end(t, now) else t
        }
        return if (next == k.trials) k else k.copy(trials = next)
    }

    private fun judge(t: Trial, r: Route, zone: ZoneId, now: Long): Trial? {
        val p = progress(t, r)
        if (p.tries.size < TARGET || p.usual.size < MIN_USUAL) return null
        val h = Routes.headToHead(p.tries, p.usual, zone)
        val sure = kotlin.math.abs(h.evidence) >= SURE_Z && kotlin.math.abs(h.medianDeltaS) >= Routes.MIN_DELTA_S && (h.evidence > 0) == (h.medianDeltaS > 0)
        val outcome = if (!sure) TrialOutcome.SAME else if (h.medianDeltaS > 0) TrialOutcome.FASTER else TrialOutcome.SLOWER
        return t.copy(endedAt = now, outcome = outcome, deltaS = h.medianDeltaS)
    }

    data class Saved(val trips: Int, val seconds: Int)

    /** What a way proved faster has given since: its trips after the answer, at the difference measured. */
    fun saved(t: Trial, r: Route): Saved? {
        val end = t.endedAt ?: return null
        if (t.outcome != TrialOutcome.FASTER) return null
        val since = r.trips.associateBy { it.id }.let { byId -> thatWay(t, r).count { byId.getValue(it).start >= end } }
        return if (since == 0) null else Saved(since, since * t.deltaS)
    }
}
