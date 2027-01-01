package es.makensi.hdyn.core.detect

import es.makensi.hdyn.core.activity.Runs
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.Simplify
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Reason
import es.makensi.hdyn.core.model.Trip
import kotlin.math.max
import kotlin.math.roundToInt

/** Nearest transit stop distance (m) to a point, or null when no stop data covers it. */
fun interface StopLookup {
    fun nearestStopM(lat: Double, lon: Double): Double?

    companion object { val NONE = StopLookup { _, _ -> null } }
}

/**
 * Turns a finished trip's raw fixes into a compact [Trip]: legs (walk, wait, vehicle, bike),
 * the vehicle told apart as car or public transport, the reasons for it, and a simplified track.
 */
object TripBuilder {
    const val STILL_MPS = 0.5
    const val WALK_MAX_MPS = 2.5
    const val BIKE_MAX_MPS = 6.5
    /** Between walking and vehicle speeds with nothing else to go on. */
    const val AMBIGUOUS_SPLIT_MPS = 3.5
    /** A gap longer than this between fixes is judged by its implied speed. */
    const val GAP_MS = 90_000L
    /** Implied speed over a gap that only a vehicle explains (metro tunnels go dark). */
    const val GAP_VEHICLE_MPS = 4.0
    const val MIN_SEGMENT_S = 60
    const val WAIT_MIN_S = 60
    const val TRACK_EPSILON_M = 12.0
    /** A stop of the vehicle this long counts as a dwell (bus stop, traffic light). */
    const val DWELL_MIN_S = 10
    const val STOP_NEAR_M = 40.0
    /** Beyond the metro and the city: gaps and breaks no longer point to public transport. */
    const val FAR_M = 60_000
    /** On such a trip, walking less than this between two rides is a break by the same vehicle. */
    const val FAR_TRANSFER_M = 300

    /** A run lasts this long; less is a dash for the bus. */
    const val MIN_RUN_S = 300
    /** Slower than this, "running" was walking briskly (8:45 min/km). */
    const val RUN_MIN_MPS = 1.9
    /** This pace held for [MIN_RUN_S] on foot is a run even if the phone only said "walking" (7:15 min/km). */
    const val RUN_SURE_MPS = 2.3
    const val RUN_MAX_MPS = 6.5
    /** Walking this long between two runs is catching one's breath. */
    const val RUN_BREAK_S = 180
    /** Stretches of running with no longer walk between them add up to [MIN_RUN_S]: run, walk, run again. */
    const val RUN_REST_S = 300
    /** After a halt the phone takes this long to say "running" again. */
    private const val RUN_RESUME_MS = 180_000L

    private enum class Label { STILL, WALK, RUN, BIKE, VEHICLE }

    private class Interval(val fromT: Long, val toT: Long, val label: Label, val distM: Double, val gap: Boolean, val midLat: Double, val midLon: Double)

    private class Segment(var label: Label, var fromT: Long, var toT: Long, val intervals: MutableList<Interval>) {
        val durS get() = ((toT - fromT) / 1000).toInt()
        val mps get() = intervals.sumOf { it.distM } / durS.coerceAtLeast(1)
    }

    /** Above this, the departure's doubt is worth narrowing from the track ([refineStart]). */
    const val REFINE_ABOVE_S = 120
    private const val REFINE_WINDOW_MS = 5 * 60_000L
    private const val WALKING_MAX_MPS = 2.5
    /** A vehicle first seen this close to the place left may have been waited for (a bus stop): keep the doubt. */
    private const val VEHICLE_NEAR_M = 500.0

    /**
     * Learning to live with a late departure. What matters is the trip's duration, and only its first, unseen
     * stretch is missing: its length is known (place left → first fix) and so is the pace right after (the
     * first minutes of fixes). So the start becomes first fix − length / pace, with a doubt of ~35 % of that
     * stretch plus a minute — small on foot. Not for a vehicle first seen near the place left (the wait at a
     * stop would hide in the gap), nor before the last time the phone was seen there.
     */
    fun refineStart(trip: OpenTrip, fixes: List<Fix>): Pair<OpenTrip, Boolean> {
        if (trip.startUncertaintyS <= REFINE_ABOVE_S) return trip to false
        val moving = fixes.filter { it.t >= trip.start && it.accM <= 60f }.sortedBy { it.t }
        val first = moving.firstOrNull() ?: return trip to false
        val window = moving.takeWhile { it.t <= first.t + REFINE_WINDOW_MS }
        val dt = (window.last().t - first.t) / 1000.0
        if (window.size < 3 || dt < 60) return trip to false
        val path = window.zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()
        val pace = (path / dt).coerceIn(0.7, 35.0)
        val unseen = Geo.distanceM(trip.fromLat, trip.fromLon, first.lat, first.lon)
        if (pace > WALKING_MAX_MPS && unseen <= VEHICLE_NEAR_M) return trip to false
        val travelS = unseen / pace
        val doubtS = (travelS * 0.35 + 60).toInt()
        if (doubtS >= trip.startUncertaintyS) return trip to false
        val start = maxOf(trip.seenAt ?: Long.MIN_VALUE, first.t - (travelS * 1000).toLong())
        return trip.copy(start = start, startUncertaintyS = doubtS) to true
    }

    fun build(
        id: String,
        trip0: OpenTrip,
        end: Long,
        toLat: Double,
        toLon: Double,
        fixes: List<Fix>,
        activities: List<ActivityEvent>,
        stops: StopLookup = StopLookup.NONE,
        timedOut: Boolean = false,
    ): Trip {
        val (trip, estimated) = refineStart(trip0, fixes)
        val start = trip.start
        val pts = ArrayList<Fix>()
        pts += Fix(start, trip.fromLat, trip.fromLon, 20f)
        fixes.asSequence()
            .filter { it.t in (start + 1) until end && it.accM <= 100f }
            .sortedBy { it.t }
            .forEach { pts += it }
        pts += Fix(end, toLat, toLon, 20f)

        val intervals = intervalsOf(pts, activities)
        var segments = smooth(segmentsOf(intervals), start, end)
        if (crawlsAreRides(segments, activities)) segments = smooth(merge(segments.toMutableList()), start, end)
        segments = findRuns(segments.toMutableList(), activities)
        val legs = ArrayList<Leg>()
        for (s in segments) {
            val mode = when (s.label) {
                Label.WALK -> Mode.WALK
                Label.RUN -> Mode.RUN
                Label.BIKE -> Mode.BIKE
                Label.VEHICLE -> Mode.VEHICLE
                Label.STILL -> Mode.WAIT
            }
            var gapS = 0; var known = 0; var near = 0
            if (s.label == Label.VEHICLE) {
                gapS = s.intervals.filter { it.gap }.sumOf { ((it.toT - it.fromT) / 1000).toInt() }
                // Dwells of the vehicle: still moments inside the ride (stops, lights).
                val dwells = s.intervals.filter { !it.gap && it.distM < 15 && (it.toT - it.fromT) / 1000 >= DWELL_MIN_S }
                val dist = dwells.mapNotNull { stops.nearestStopM(it.midLat, it.midLon) }
                known = dist.size; near = dist.count { it <= STOP_NEAR_M }
            }
            legs += Leg(
                mode, ((s.fromT - start) / 1000).toInt(), ((s.toT - start) / 1000).toInt(),
                s.intervals.filter { it.label != Label.STILL }.sumOf { it.distM }.roundToInt(),
                gapS = gapS, stopsKnown = known, stopsNear = near,
            )
        }
        val (finalLegs, reasons) = classify(legs)
        val mode = dominantMode(finalLegs)
        val allReasons = when (mode) {
            Mode.WALK -> listOf(Reason.WALK_SPEED)
            Mode.RUN -> listOf(if (activities.any { it.activity == Activity.RUNNING }) Reason.ACTIVITY_RUN else Reason.RUN_SPEED)
            Mode.BIKE -> listOf(if (activities.any { it.activity == Activity.ON_BICYCLE }) Reason.ACTIVITY_BIKE else Reason.BIKE_SPEED)
            else -> reasons
        }

        val track = pts.map { TrackPoint(it.lat, it.lon, ((it.t - start) / 1000).toInt()) }
        val simple = Simplify.douglasPeucker(track, TRACK_EPSILON_M)
        val distance = simple.zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()
        val stopsS = finalLegs.filter { it.mode == Mode.WAIT }.sumOf { it.durationS }
        val run = if (mode == Mode.RUN) Runs.measure(finalLegs, start, pts) else null
        return Trip(
            id = id,
            start = start,
            end = end,
            startUncertaintyS = trip.startUncertaintyS,
            startEstimated = estimated,
            fromLat = trip.fromLat,
            fromLon = trip.fromLon,
            toLat = toLat,
            toLon = toLon,
            // One length for a trip that was all run.
            distanceM = run?.distanceM?.takeIf { finalLegs.all { it.mode == Mode.RUN } } ?: distance.roundToInt(),
            track = TrackCodec.encode(simple),
            legs = finalLegs,
            mode = mode,
            reasons = allReasons,
            excluded = timedOut,
            stopsS = if (mode == Mode.TRANSIT) 0 else stopsS,
            run = run,
        )
    }

    fun dominantMode(legs: List<Leg>): Mode {
        val moving = legs.filter { it.mode != Mode.WAIT && it.mode != Mode.WALK }
        if (moving.isEmpty()) return Mode.WALK
        // A short run in a long walk leaves it a walk.
        if (moving.all { it.mode == Mode.RUN } && moving.sumOf { it.durationS } * 2 < legs.filter { it.mode == Mode.WALK }.sumOf { it.durationS }) return Mode.WALK
        return moving.groupBy { it.mode }.maxBy { (_, l) -> l.sumOf { it.durationS } }.key
    }

    private fun activityAt(t: Long, activities: List<ActivityEvent>): Activity? =
        activities.filter { it.enter && it.t <= t }.maxByOrNull { it.t }?.activity

    private fun intervalsOf(pts: List<Fix>, activities: List<ActivityEvent>): List<Interval> {
        val out = ArrayList<Interval>()
        val sorted = activities.sortedBy { it.t }
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val dt = b.t - a.t
            if (dt <= 0) continue
            val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
            // The two fixes' doubt is a deadband: jitter while standing is not walking.
            val effective = max(0.0, d - (a.accM + b.accM) / 2.0)
            val gap = dt > GAP_MS
            val v = (if (gap) d else effective) / (dt / 1000.0)
            val act = activityAt(b.t, sorted)
            // Said "still" at the kerb and already off again: what it was doing before, it does now.
            val resumed = act == Activity.STILL && sorted.lastOrNull { it.enter && it.t <= b.t && it.activity != Activity.STILL }?.activity == Activity.RUNNING &&
                b.t - sorted.last { it.enter && it.t <= b.t }.t <= RUN_RESUME_MS
            val label = when {
                gap && v >= GAP_VEHICLE_MPS -> Label.VEHICLE
                // A runner's step is often shorter than the fixes' doubt: the phone's word and the bare speed settle it.
                !gap && act == Activity.RUNNING && d / (dt / 1000.0) in RUN_MIN_MPS..RUN_MAX_MPS -> Label.RUN
                v < STILL_MPS -> Label.STILL
                act == Activity.RUNNING && d / (dt / 1000.0) in (if (gap) RUN_MIN_MPS else 0.0)..RUN_MAX_MPS -> Label.RUN
                resumed && !gap && v >= RUN_MIN_MPS && v <= RUN_MAX_MPS -> Label.RUN
                act == Activity.IN_VEHICLE && v > 1.5 -> Label.VEHICLE
                act == Activity.ON_BICYCLE && v > 1.5 -> Label.BIKE
                v <= WALK_MAX_MPS -> Label.WALK
                (act == Activity.WALKING || act == Activity.RUNNING) && v <= 4.5 -> Label.WALK
                v <= AMBIGUOUS_SPLIT_MPS -> Label.WALK
                else -> Label.VEHICLE
            }
            out += Interval(a.t, b.t, label, d, gap && label == Label.VEHICLE, (a.lat + b.lat) / 2, (a.lon + b.lon) / 2)
        }
        return out
    }

    private fun segmentsOf(intervals: List<Interval>): MutableList<Segment> {
        val out = ArrayList<Segment>()
        for (iv in intervals) {
            val last = out.lastOrNull()
            if (last != null && last.label == iv.label) {
                last.toT = iv.toT; last.intervals += iv
            } else {
                out += Segment(iv.label, iv.fromT, iv.toT, mutableListOf(iv))
            }
        }
        return out
    }

    private fun smooth(input: MutableList<Segment>, start: Long, end: Long): List<Segment> {
        var segs = input
        if (segs.isEmpty()) return listOf(Segment(Label.WALK, start, end, mutableListOf()))
        // 1. Stops inside a vehicle ride are the ride (lights, stations).
        for (i in 1 until segs.size - 1) {
            if (segs[i].label == Label.STILL && segs[i - 1].label == Label.VEHICLE && segs[i + 1].label == Label.VEHICLE) segs[i].label = Label.VEHICLE
        }
        segs = merge(segs)
        // 2. Blips shorter than a minute join the longer neighbour (still ones only if they
        //    are not the wait between walking and a vehicle).
        var changed = true
        while (changed && segs.size > 1) {
            changed = false
            val i = segs.indices.filter { segs[it].durS < MIN_SEGMENT_S }.minByOrNull { segs[it].durS } ?: break
            val prev = segs.getOrNull(i - 1); val next = segs.getOrNull(i + 1)
            val target = when {
                prev == null -> next!!
                next == null -> prev
                prev.durS >= next.durS -> prev
                else -> next
            }
            target.fromT = minOf(target.fromT, segs[i].fromT)
            target.toT = maxOf(target.toT, segs[i].toT)
            target.intervals += segs[i].intervals
            target.intervals.sortBy { it.fromT }
            segs.removeAt(i)
            segs = merge(segs)
            changed = true
        }
        // 3. Standing still: next to a vehicle it is waiting; at the ends or among walking, walking.
        for (i in segs.indices) {
            if (segs[i].label != Label.STILL) continue
            val prev = segs.getOrNull(i - 1)?.label; val next = segs.getOrNull(i + 1)?.label
            val byVehicle = prev == Label.VEHICLE || next == Label.VEHICLE
            segs[i].label = when {
                prev == Label.VEHICLE && next == null -> Label.VEHICLE // parking at the end is the ride
                byVehicle && segs[i].durS >= WAIT_MIN_S -> Label.STILL // a wait: kept as its own leg
                else -> prev ?: next ?: Label.WALK
            }
        }
        segs = merge(segs)
        segs.first().fromT = start
        segs.last().toT = end
        return segs
    }

    /**
     * A vehicle in a jam goes at walking pace. Next to a ride, with the phone's last word on moving being "in a
     * vehicle" and none about walking, it is the same ride. True if something changed.
     */
    private fun crawlsAreRides(segs: List<Segment>, activities: List<ActivityEvent>): Boolean {
        val moving = activities.filter { it.enter && it.activity != Activity.STILL }.sortedBy { it.t }
        val ride = segs.map { it.label == Label.VEHICLE }
        var changed = false
        for ((i, s) in segs.withIndex()) {
            if (s.label != Label.WALK || !(ride.getOrElse(i - 1) { false } || ride.getOrElse(i + 1) { false })) continue
            if (moving.any { it.activity != Activity.IN_VEHICLE && it.t in s.fromT - MIN_SEGMENT_S * 1000L..s.toT }) continue
            if (moving.lastOrNull { it.t <= s.fromT + MIN_SEGMENT_S * 1000L }?.activity != Activity.IN_VEHICLE) continue
            s.label = Label.VEHICLE; changed = true
        }
        return changed
    }

    /** What the phone called running, if it was long and quick enough; and a running pace held on foot. */
    private fun findRuns(input: MutableList<Segment>, activities: List<ActivityEvent>): List<Segment> {
        for (i in 1 until input.size - 1) {
            if (input[i].label == Label.WALK && input[i].durS <= RUN_BREAK_S && input[i - 1].label == Label.RUN && input[i + 1].label == Label.RUN) input[i].label = Label.RUN
        }
        val segs = merge(input)
        val moving = activities.filter { it.enter && it.activity != Activity.STILL }.sortedBy { it.t }
        val onFoot = setOf(Activity.WALKING, Activity.RUNNING)
        // Each group of stretches with short walks between them is judged as one run.
        val notRun = ArrayList<Segment>()
        var g = 0
        while (g < segs.size) {
            if (segs[g].label != Label.RUN) { g++; continue }
            val group = arrayListOf(segs[g])
            while (g + 2 < segs.size && segs[g + 1].label == Label.WALK && segs[g + 1].durS <= RUN_REST_S && segs[g + 2].label == Label.RUN) { g += 2; group += segs[g] }
            val s = group.sumOf { it.durS }
            if (s < MIN_RUN_S || group.sumOf { x -> x.intervals.sumOf { it.distM } } / s < RUN_MIN_MPS) notRun += group
            g++
        }
        for ((i, s) in segs.withIndex()) when (s.label) {
            Label.RUN -> if (s in notRun) s.label = Label.WALK
            Label.WALK -> {
                // Next to a ride it may be the ride, crawling.
                val byRide = segs.getOrNull(i - 1)?.label == Label.VEHICLE || segs.getOrNull(i + 1)?.label == Label.VEHICLE
                if (byRide || s.durS < MIN_RUN_S || s.mps !in RUN_SURE_MPS..RUN_MAX_MPS) continue
                val said = moving.lastOrNull { it.t <= s.fromT + MIN_SEGMENT_S * 1000L }?.activity
                if (said in onFoot && moving.none { it.activity !in onFoot && it.t in s.fromT..s.toT }) s.label = Label.RUN
            }
            else -> Unit
        }
        return merge(segs)
    }

    private fun merge(segs: MutableList<Segment>): MutableList<Segment> {
        val out = ArrayList<Segment>()
        for (s in segs) {
            val last = out.lastOrNull()
            if (last != null && last.label == s.label) {
                last.toT = s.toT; last.intervals += s.intervals
            } else out += s
        }
        return out
    }

    /**
     * Car or public transport, by evidence a person would also use: a wait before boarding, the
     * phone going dark underground, changing vehicles, a long walk to the vehicle, a vehicle
     * that leaves from the door, and (when the user allowed downloading stops) whether the
     * vehicle stopped at stops. Works on legs alone, so merged trips are judged again whole.
     */
    fun classify(legsIn: List<Leg>): Pair<List<Leg>, List<Reason>> {
        val legs = legsIn.map { if (it.mode == Mode.CAR || it.mode == Mode.TRANSIT) it.copy(mode = Mode.VEHICLE) else it }
        val vIdx = legs.indices.filter { legs[it].mode == Mode.VEHICLE }
        if (vIdx.isEmpty()) return legs to emptyList()
        val reasons = ArrayList<Reason>()
        var score = 0
        val vehicleS = vIdx.sumOf { legs[it].durationS }
        val gapS = vIdx.sumOf { legs[it].gapS }
        // On a long drive the phone loses its position in the open too, and a break is a break: none of it says "metro".
        val far = vIdx.sumOf { legs[it].distanceM } > FAR_M
        if (!far && (gapS >= maxOf(120, vehicleS / 10) || (vehicleS > 0 && gapS >= vehicleS / 4))) { score += 3; reasons += Reason.UNDERGROUND_GAPS }
        val first = vIdx.first()
        val walkBefore = (0 until first).filter { legs[it].mode == Mode.WALK }.sumOf { legs[it].durationS }
        val waitBefore = vIdx.any { i -> i > 0 && legs[i - 1].mode == Mode.WAIT && legs[i - 1].durationS >= WAIT_MIN_S &&
            // Halted between two rides without walking is a jam or a stop on the way, not a wait to board.
            legs.getOrNull(i - 2)?.isVehicle != true && !(far && i > first) &&
            // Nor is sitting in the car before setting off: one walks to a stop.
            !(i == first && walkBefore == 0) }
        // Over a long way each sign is weak alone (a car also waits, stops by bus stops and takes breaks): it takes three.
        val sign = if (far) 1 else 2
        if (waitBefore) { score += sign; reasons += Reason.WAITED_BEFORE_VEHICLE }
        val transfers = vIdx.zipWithNext().count { (a, b) ->
            (a + 1 until b).filter { legs[it].mode == Mode.WALK }.let { w -> w.isNotEmpty() && (!far || w.sumOf { legs[it].distanceM } >= FAR_TRANSFER_M) }
        }
        if (transfers > 0) { score += sign; reasons += Reason.TRANSFER }
        if (walkBefore >= 240) { score += 1; reasons += Reason.LONG_WALK_TO_VEHICLE }
        if ((legs[first].fromS <= 120 || walkBefore == 0) && !waitBefore) { score -= 2; reasons += Reason.VEHICLE_FROM_DOOR }
        val known = vIdx.sumOf { legs[it].stopsKnown }
        if (known >= 3) {
            val near = vIdx.sumOf { legs[it].stopsNear }.toDouble() / known
            if (near >= 0.6) { score += sign; reasons += Reason.STOPS_AT_TRANSIT }
            else if (near < 0.25) { score -= 1; reasons += Reason.STOPS_OFF_TRANSIT }
        }
        val mode = if (score >= (if (far) 3 else 2)) Mode.TRANSIT else Mode.CAR
        if (mode == Mode.CAR && reasons.isEmpty()) reasons += Reason.ACTIVITY_VEHICLE
        return legs.map { if (it.mode == Mode.VEHICLE) it.copy(mode = mode) else it } to reasons
    }
}
