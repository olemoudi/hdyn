package es.makensi.hdyn.core.transit

import es.makensi.hdyn.core.geo.Geo
import kotlin.math.floor

/** A ride of a journey: stops are indexes of the [Timetable], times are seconds of the service day. */
class Ride(val trip: Int, val from: Int, val to: Int, val dep: Int, val arr: Int, val halts: Int, val path: IntArray)

/** Door to door, leaving at [leave]. */
class Journey(val leave: Int, val arrive: Int, val walkS: Int, val rides: List<Ride>) {
    val totalS get() = arrive - leave
}

/**
 * Door-to-door journeys over a [Timetable], leaving at a given moment: the walk to the stop, the wait, the rides
 * (up to [MAX_RIDES]), the changes and the walk at the end. One pass over the day's rides per ride taken
 * ("connection scan"), so a change has to earn its keep.
 */
class JourneyPlanner(private val t: Timetable, private val paceMps: Double) {
    private val n = t.stopLat.size
    private val cells = HashMap<Long, IntList>()
    private val changes = arrayOfNulls<IntArray>(n)

    init { for (s in 0 until n) cells.getOrPut(cell(t.stopLat[s], t.stopLon[s])) { IntList(8) }.add(s) }

    private fun cell(lat: Double, lon: Double, dy: Int = 0, dx: Int = 0) =
        ((floor(lat / CELL).toLong() + dy) shl 32) xor ((floor(lon / CELL).toLong() + dx) and 0xffffffffL)

    private inline fun near(lat: Double, lon: Double, radiusM: Double, f: (Int, Double) -> Unit) {
        val r = (radiusM / (CELL * 85_000)).toInt() + 1 // a degree of longitude is ~85 km here
        for (dy in -r..r) for (dx in -r..r) {
            val c = cells[cell(lat, lon, dy, dx)] ?: continue
            for (i in 0 until c.size) {
                val d = Geo.distanceM(lat, lon, t.stopLat[c[i]], t.stopLon[c[i]])
                if (d <= radiusM) f(c[i], d)
            }
        }
    }

    private fun walkS(straightM: Double) = (straightM * 1.25 / paceMps).toInt()

    /** Stop, seconds, stop, seconds…: where one can change to from [s], itself included. */
    private fun changesFrom(s: Int): IntArray = changes[s] ?: run {
        val out = IntList(16)
        near(t.stopLat[s], t.stopLon[s], CHANGE_M) { o, d ->
            val a = t.stopNet[s]; val b = t.stopNet[o]
            // Under the same roof there is no need to go up to the street, but there are corridors.
            val time = if (a == b && d < SAME_STATION_M) (if (a == TransitNet.EMT) 60 else STATION_CHANGE_S) else exitS(a) + walkS(d) + enterS(b)
            out.add(o); out.add(time)
        }
        IntArray(out.size) { out[it] }.also { changes[s] = it }
    }

    /** From (lat, lon) to (lat, lon) leaving at [leave] (seconds of the service day); null when no ride helps. */
    fun plan(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, leave: Int): Journey? {
        val access = IntArray(n) { -1 }; val egress = IntArray(n) { -1 }
        near(fromLat, fromLon, ACCESS_M) { s, d -> access[s] = walkS(d) }
        near(toLat, toLon, ACCESS_M) { s, d -> egress[s] = walkS(d) }

        var ready = IntArray(n) { if (access[it] < 0) NEVER else leave + access[it] + enterS(t.stopNet[it]) }
        class Round(val on: IntArray, val off: IntArray, val out: IntArray, val came: IntArray)
        val rounds = ArrayList<Round>()
        var best: Pair<Int, Int>? = null // round, last stop
        var bestCost = Int.MAX_VALUE; var bestArrive = 0
        val begin = lowerBound(leave)
        for (k in 0 until MAX_RIDES) {
            val on = IntArray(t.line.size) { -1 } // by trip: the ride where it is boarded
            val off = IntArray(n) { NEVER } // by stop: getting off
            val out = IntArray(n) { -1 } // …from which ride
            val next = IntArray(n) { NEVER }; val came = IntArray(n) { -1 }
            for (c in begin until t.size) {
                val d = t.dep[c]
                if (d - k * CHANGE_COST_S > bestCost || d > leave + MAX_JOURNEY_S) break
                val tr = t.trip[c]
                if (on[tr] < 0) { if (ready[t.from[c]] <= d) on[tr] = c else continue }
                val s = t.to[c]; val a = t.arr[c]
                if (a >= off[s]) continue
                off[s] = a; out[s] = c
                if (egress[s] >= 0) {
                    val end = a + exitS(t.stopNet[s]) + egress[s]
                    if (end + k * CHANGE_COST_S < bestCost) { bestCost = end + k * CHANGE_COST_S; bestArrive = end; best = k to s }
                }
                val ch = changesFrom(s)
                for (i in ch.indices step 2) if (a + ch[i + 1] < next[ch[i]]) { next[ch[i]] = a + ch[i + 1]; came[ch[i]] = s }
            }
            rounds += Round(on, off, out, came)
            ready = next
        }

        var (k, s) = best ?: return null
        val rides = ArrayList<Ride>()
        val last = s
        while (true) {
            val r = rounds[k]
            val outC = r.out[s]; val tr = t.trip[outC]; val onC = r.on[tr]
            val path = ArrayList<Int>(); path += t.from[onC]
            for (c in onC..outC) if (t.trip[c] == tr) path += t.to[c]
            rides += Ride(tr, t.from[onC], s, t.dep[onC], t.arr[outC], path.size - 1, path.toIntArray())
            if (k == 0) break
            s = rounds[k - 1].came[t.from[onC]]; k--
        }
        rides.reverse()
        val walk = access[rides[0].from] + egress[last] + rides.zipWithNext { a, b ->
            walkS(Geo.distanceM(t.stopLat[a.to], t.stopLon[a.to], t.stopLat[b.from], t.stopLon[b.from]))
        }.sum()
        return Journey(leave, bestArrive, walk, rides)
    }

    private fun lowerBound(v: Int): Int {
        var lo = 0; var hi = t.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (t.dep[m] < v) lo = m + 1 else hi = m }
        return lo
    }

    companion object {
        const val MAX_RIDES = 4
        const val ACCESS_M = 1_200.0
        private const val CHANGE_M = 350.0
        private const val SAME_STATION_M = 150.0
        private const val STATION_CHANGE_S = 180
        /** A change is worth it only if it saves this. */
        private const val CHANGE_COST_S = 180
        const val MAX_JOURNEY_S = 3 * 3600
        private const val CELL = 0.004
        private const val NEVER = Int.MAX_VALUE / 2

        /** Street to platform, and back. */
        private fun enterS(n: TransitNet) = when (n) { TransitNet.METRO -> 90; TransitNet.CERCANIAS -> 120; TransitNet.LIGHT_RAIL -> 30; TransitNet.EMT -> 30 }
        private fun exitS(n: TransitNet) = when (n) { TransitNet.METRO -> 75; TransitNet.CERCANIAS -> 90; TransitNet.LIGHT_RAIL -> 20; TransitNet.EMT -> 0 }
    }
}
