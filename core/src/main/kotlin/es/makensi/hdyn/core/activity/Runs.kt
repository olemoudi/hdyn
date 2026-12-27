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
    /** Seconds a kilometre. */
    val paceS: Int get() = if (info.distanceM <= 0) 0 else (info.durationS * 1000L / info.distanceM).toInt()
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
        val seen = kept.map { TrackPoint(it.lat, it.lon, ((it.t - start) / 1000).toInt()) }
        return info(if (runs.first() === legs.first()) unseen(pts.first(), seen) + seen else seen)
    }

    /**
     * The way from the door to the first fix was run too, but the departure is dated by a guess, and half a minute
     * wrong is a record that never was: it is timed at the pace of the first minutes measured.
     */
    private fun unseen(door: Fix, seen: List<TrackPoint>): List<TrackPoint> {
        val first = seen.firstOrNull() ?: return emptyList()
        val m = Geo.distanceM(door.lat, door.lon, first.lat, first.lon)
        val window = seen.takeWhile { it.tS <= first.tS + 300 }
        val s = window.last().tS - first.tS
        val run = window.zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()
        if (m > MAX_UNSEEN_M || s < 60 || run <= 0) return emptyList()
        return listOf(TrackPoint(door.lat, door.lon, first.tS - (m * s / run).roundToInt()))
    }

    /** Two halves joined over a short stop: what each kilometre took is no longer known. */
    fun join(a: RunInfo?, b: RunInfo?, offsetS: Int): RunInfo? {
        if (a == null) return b?.let { it.copy(fromS = it.fromS + offsetS) }
        if (b == null) return a
        return RunInfo(
            a.fromS, b.fromS + offsetS + b.durationS - a.fromS, a.distanceM + b.distanceM,
            best = (a.best.keys + b.best.keys).associateWith { d -> minOf(a.best[d] ?: Int.MAX_VALUE, b.best[d] ?: Int.MAX_VALUE) },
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
        fun timeAt(m: Double, from: Int): Double? {
            var i = from
            while (i < at.size && at[i] < m) i++
            if (i >= at.size) return null
            if (i == 0 || at[i] == at[i - 1]) return pts[i].tS.toDouble()
            return pts[i - 1].tS + (pts[i].tS - pts[i - 1].tS) * (m - at[i - 1]) / (at[i] - at[i - 1])
        }
        val marks = generateSequence(1) { it + 1 }.map { timeAt(it * 1000.0, 0) }.takeWhile { it != null }.map { it!! }.toList()
        val splits = (listOf(pts[0].tS.toDouble()) + marks).zipWithNext { a, b -> (b - a).roundToInt() }
        val best = DISTANCES.filter { it <= line }.associateWith { d ->
            var min = Double.MAX_VALUE
            var j = 0
            for (i in pts.indices) {
                while (j < at.size && at[j] < at[i] + d) j++
                if (j >= at.size) break
                min = minOf(min, timeAt(at[i] + d, j)!! - pts[i].tS)
            }
            min.roundToInt()
        }
        return RunInfo(pts[0].tS.coerceAtLeast(0), pts.last().tS - pts[0].tS, line.roundToInt(), splits, best)
    }
}
