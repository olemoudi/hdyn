package es.makensi.hdyn.core.activity

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.Simplify
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.RunInfo
import es.makensi.hdyn.core.model.Trip
import kotlin.math.roundToInt

/** A trip that was a run, and its numbers. */
data class Run(val trip: Trip, val info: RunInfo) {
    /** Seconds a kilometre, on the move. */
    val paceS: Int get() = if (info.distanceM <= 0) 0 else (info.movingS * 1000L / info.distanceM).toInt()
}

object Runs {
    /** Metres with a fastest time of their own: 1, 5 and 10 km, half and full marathon. */
    val DISTANCES = listOf(1_000, 5_000, 10_000, 21_097, 42_195)
    /** A step quicker than this is a jump of the position, not of the runner. */
    private const val JUMP_MPS = 7.5
    /** Farther than this, the straight line from the door is not the way that was run. */
    private const val MAX_UNSEEN_M = 1_500.0
    private const val MAX_BLIND_MS = 300_000L
    private const val MAX_ACC_M = 50f
    private const val EPSILON_M = 6.0
    /** Fixes that stay this close (or within their own doubt) at less than [HALT_MPS] are a halt; a slow walk is not. */
    private const val HALT_M = 15.0
    private const val HALT_MPS = 0.75
    /** Shorter is lost between two fixes. */
    private const val HALT_MIN_S = 10
    private const val USUAL_MPS = 2.7

    fun of(t: Trip): Run? {
        if (t.effectiveMode != Mode.RUN) return null
        val info = t.run ?: fromTrack(t)
        return if (info.distanceM <= 0 || info.durationS <= 0) null else Run(t, info)
    }

    /** Newest first; without the ones left out of the statistics. */
    fun all(trips: List<Trip>): List<Run> = trips.filter { !it.excluded }.mapNotNull(::of).sortedByDescending { it.trip.start }

    /** From the first running leg to the last. [pts]: the place left, the fixes and the place reached. */
    fun measure(legs: List<Leg>, start: Long, pts: List<Fix>): RunInfo? {
        val runs = legs.filter { it.mode == Mode.RUN }
        if (runs.isEmpty() || pts.isEmpty()) return null
        val from = start + runs.first().fromS * 1000L
        val to = start + runs.last().toS * 1000L
        val kept = ArrayList<Fix>()
        for (f in pts.drop(1)) {
            if (f.t !in from..to || f.accM > MAX_ACC_M) continue
            val prev = kept.lastOrNull()
            if (prev != null) {
                val mps = Geo.distanceM(prev.lat, prev.lon, f.lat, f.lon) / ((f.t - prev.t) / 1000.0).coerceAtLeast(0.001)
                if (mps > JUMP_MPS) continue
            }
            kept += f
        }
        // Blind for long (no GPS left for the day): a straight line would be neither the way nor the pace.
        if (kept.isEmpty() || (kept.map { it.t } + to).zipWithNext().any { (a, b) -> b - a > MAX_BLIND_MS }) return null
        val seen = haltsGathered(kept, start)
        return info(if (runs.first() === legs.first()) unseen(pts.first(), seen) + seen else seen)
    }

    /**
     * The fixes as points, each halt (a light, a drink) gathered into one spot with the moment it began and the moment it
     * ended: two points in the same place. So its trembling adds no metres, and it can be taken off the pace. Both moments
     * are worked out from the fixes around it at the runner's own speed, since a fix every 10 s does not catch them.
     */
    private fun haltsGathered(f: List<Fix>, start: Long): List<TrackPoint> {
        fun s(i: Int) = (f[i].t - start) / 1000.0
        fun d(i: Int, lat: Double, lon: Double) = Geo.distanceM(f[i].lat, f[i].lon, lat, lon)
        val halts = ArrayList<IntRange>()
        var i = 0
        while (i < f.size) {
            var j = i
            var r = maxOf(HALT_M, f[i].accM.toDouble())
            while (j + 1 < f.size) {
                val wider = maxOf(r, f[j + 1].accM.toDouble())
                if (d(j + 1, f[i].lat, f[i].lon) > wider) break
                r = wider; j++
            }
            if (j > i && s(j) - s(i) >= r / HALT_MPS) {
                // A halt whose positions wander is found in pieces.
                val prev = halts.lastOrNull()
                if (prev != null && i - prev.last <= 1) halts[halts.lastIndex] = prev.first..j else halts += i..j
                i = j + 1
            } else i++
        }
        val speeds = f.indices.mapNotNull { k ->
            if (halts.any { k in it }) return@mapNotNull null
            val n = (k + 1 until f.size).firstOrNull { s(it) - s(k) >= 20 } ?: return@mapNotNull null
            if (halts.any { it.first <= n && it.last >= k }) null else d(n, f[k].lat, f[k].lon) / (s(n) - s(k))
        }.sorted()
        val mps = speeds.getOrNull(speeds.size / 2)?.coerceIn(1.5, JUMP_MPS) ?: USUAL_MPS
        val out = ArrayList<TrackPoint>()
        var k = 0
        for (h in halts) {
            val lat = h.map { f[it].lat }.average(); val lon = h.map { f[it].lon }.average()
            val before = (h.first - 1).takeIf { it >= 0 }; val after = (h.last + 1).takeIf { it < f.size }
            val from = before?.let { s(it) + d(it, lat, lon) / mps } ?: s(h.first)
            val to = after?.let { s(it) - d(it, lat, lon) / mps } ?: s(h.last)
            if (to - from < HALT_MIN_S) continue
            while (k < h.first) { out += TrackPoint(f[k].lat, f[k].lon, s(k).toInt()); k++ }
            out += TrackPoint(lat, lon, from.roundToInt()); out += TrackPoint(lat, lon, to.roundToInt())
            k = h.last + 1
        }
        while (k < f.size) { out += TrackPoint(f[k].lat, f[k].lon, s(k).toInt()); k++ }
        return out
    }

    private fun isHalt(a: TrackPoint, b: TrackPoint) = a.lat == b.lat && a.lon == b.lon && b.tS - a.tS >= HALT_MIN_S

    /**
     * The way from the door to the first fix was run too, but the departure is dated by a guess, and half a minute
     * wrong is a record that never was: it is timed at the pace of the first minutes measured.
     */
    private fun unseen(door: Fix, seen: List<TrackPoint>): List<TrackPoint> {
        val first = seen.firstOrNull() ?: return emptyList()
        val m = Geo.distanceM(door.lat, door.lon, first.lat, first.lon)
        val window = seen.takeWhile { it.tS <= first.tS + 300 }
        val s = window.last().tS - first.tS - window.zipWithNext().sumOf { (a, b) -> if (isHalt(a, b)) b.tS - a.tS else 0 }
        val run = window.zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()
        if (m > MAX_UNSEEN_M || s < 60 || run <= 0) return emptyList()
        return listOf(TrackPoint(door.lat, door.lon, first.tS - (m * s / run).roundToInt()))
    }

    /** Two halves joined over a short stop, which is one more halt: what each kilometre took is no longer known. */
    fun join(a: RunInfo?, b: RunInfo?, offsetS: Int): RunInfo? {
        if (a == null) return b?.let { it.copy(fromS = it.fromS + offsetS) }
        if (b == null) return a
        return RunInfo(
            a.fromS, b.fromS + offsetS + b.durationS - a.fromS, a.distanceM + b.distanceM,
            best = (a.best.keys + b.best.keys).associateWith { d -> minOf(a.best[d] ?: Int.MAX_VALUE, b.best[d] ?: Int.MAX_VALUE) },
            pausedS = a.pausedS + b.pausedS + (b.fromS + offsetS - a.fromS - a.durationS).coerceAtLeast(0),
        )
    }

    /** A run the user named, or without its numbers: length and time only. The kept track cannot tell the pace inside. */
    private fun fromTrack(t: Trip) = RunInfo(0, t.durationS, t.distanceM)

    private fun info(pts: List<TrackPoint>): RunInfo? {
        if (pts.size < 2) return null
        val raw = DoubleArray(pts.size)
        for (i in 1 until pts.size) raw[i] = raw[i - 1] + Geo.distanceM(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
        // Positions tremble, and the trembling adds metres: the length is that of the smoothed line.
        val line = Simplify.douglasPeucker(pts, EPSILON_M).zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()
        if (raw.last() <= 0) return null
        val at = DoubleArray(raw.size) { raw[it] * line / raw.last() }
        // The clock that stops when the runner does.
        val moving = IntArray(pts.size)
        for (i in 1 until pts.size) moving[i] = moving[i - 1] + if (isHalt(pts[i - 1], pts[i])) 0 else pts[i].tS - pts[i - 1].tS
        val elapsed = IntArray(pts.size) { pts[it].tS }
        fun timeAt(m: Double, from: Int, clock: IntArray): Double? {
            var i = from
            while (i < at.size && at[i] < m) i++
            if (i >= at.size) return null
            if (i == 0 || at[i] == at[i - 1]) return clock[i].toDouble()
            return clock[i - 1] + (clock[i] - clock[i - 1]) * (m - at[i - 1]) / (at[i] - at[i - 1])
        }
        val marks = generateSequence(1) { it + 1 }.map { timeAt(it * 1000.0, 0, moving) }.takeWhile { it != null }.map { it!! }.toList()
        val splits = (listOf(0.0) + marks).zipWithNext { a, b -> (b - a).roundToInt() }
        val best = DISTANCES.filter { it <= line }.associateWith { d ->
            var min = Double.MAX_VALUE
            var j = 0
            for (i in pts.indices) {
                while (j < at.size && at[j] < at[i] + d) j++
                if (j >= at.size) break
                min = minOf(min, timeAt(at[i] + d, j, elapsed)!! - pts[i].tS)
            }
            min.roundToInt()
        }
        return RunInfo(pts[0].tS.coerceAtLeast(0), pts.last().tS - pts[0].tS, line.roundToInt(), splits, best, pausedS = pts.last().tS - pts[0].tS - moving.last())
    }
}
