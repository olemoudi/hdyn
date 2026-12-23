package es.makensi.hdyn.core.roads

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Mode
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.InputStream
import java.util.PriorityQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/** A way through the network: its line, length, and time without traffic. */
data class RoadPath(val points: List<TrackPoint>, val meters: Double, val seconds: Double)

/**
 * The streets of a few tiles as one mode may use them: directed pieces of street between two nodes, with
 * one-way streets, private roads and forbidden turns respected. Everything happens in memory on the phone.
 */
class RoadGraph private constructor(
    private val lat: DoubleArray,
    private val lon: DoubleArray,
    private val signal: BooleanArray,
    private val from: IntArray,
    private val to: IntArray,
    private val meters: FloatArray,
    private val seconds: FloatArray,
    private val way: LongArray,
    private val turns: Map<Int, List<Turn>>,
    private val mode: Mode,
) {
    val edgeCount: Int get() = from.size

    /** Edges leaving node n: outEdges[outStart[n] until outStart[n + 1]]. */
    private val outStart = IntArray(lat.size + 1)
    private val outEdges = IntArray(from.size)

    init {
        for (n in from) outStart[n + 1]++
        for (i in 1..lat.size) outStart[i] += outStart[i - 1]
        val next = outStart.copyOf()
        for (e in from.indices) outEdges[next[from[e]]++] = e
    }

    private class Turn(val fromWay: Long, val toWay: Long, val only: Boolean)
    private class Snap(val edge: Int, val f: Double, val offM: Double)
    private class Label(val cost: Double, val edge: Int) : Comparable<Label> {
        override fun compareTo(other: Label) = cost.compareTo(other.cost)
    }

    enum class Metric { TIME, DISTANCE }

    fun fastest(a: TrackPoint, b: TrackPoint): RoadPath? = search(a, b, Metric.TIME) { 1.0 }
    fun shortest(a: TrackPoint, b: TrackPoint): RoadPath? = search(a, b, Metric.DISTANCE) { 1.0 }

    /**
     * [track] laid on the streets: the best way when leaving the track costs [OFF_TRACK] times more. Null when
     * what comes out is not that trip (streets missing on the map, a track with holes).
     */
    fun follow(track: List<TrackPoint>): RoadPath? {
        if (track.size < 2) return null
        val near = Corridor(track, FOLLOW_M)
        val p = search(track.first(), track.last(), Metric.TIME) { e ->
            val mLat = (lat[from[e]] + lat[to[e]]) / 2; val mLon = (lon[from[e]] + lon[to[e]]) / 2
            if (near.contains(mLat, mLon)) 1.0 else OFF_TRACK
        } ?: return null
        val trackM = track.zipWithNext { x, y -> Geo.distanceM(x.lat, x.lon, y.lat, y.lon) }.sum()
        val same = near.share(p.points) >= FOLLOW_SHARE && Corridor(p.points, FOLLOW_M).share(track) >= FOLLOW_SHARE
        return p.takeIf { same && it.meters in trackM * 0.75..trackM * 1.25 }
    }

    private fun search(a: TrackPoint, b: TrackPoint, metric: Metric, factor: (Int) -> Double): RoadPath? {
        val starts = snap(a); val ends = snap(b).associateBy { it.edge }
        if (starts.isEmpty() || ends.isEmpty()) return null
        val timed = metric == Metric.TIME
        fun w(e: Int) = (if (timed) seconds[e] else meters[e]).toDouble() * factor(e)
        fun off(m: Double) = if (timed) m / 1.3 else m
        val cost = DoubleArray(from.size) { Double.MAX_VALUE }
        val prev = IntArray(from.size) { -1 }
        val q = PriorityQueue<Label>()
        var best = Double.MAX_VALUE; var bestPrev = -1; var bestEnd: Snap? = null; var bestStart: Snap? = null
        for (s in starts) {
            val c = off(s.offM) + w(s.edge) * (1 - s.f)
            if (c < cost[s.edge]) { cost[s.edge] = c; q += Label(c, s.edge) }
            val t = ends[s.edge]
            if (t != null && t.f >= s.f) {
                val direct = off(s.offM + t.offM) + w(s.edge) * (t.f - s.f)
                if (direct < best) { best = direct; bestPrev = -1; bestEnd = t; bestStart = s }
            }
        }
        while (q.isNotEmpty()) {
            val l = q.poll()
            if (l.cost > cost[l.edge]) continue
            if (l.cost >= best) break
            val e = l.edge
            val n = to[e]
            val atLight = if (timed && signal[n]) SIGNAL_S else 0.0
            for (i in outStart[n] until outStart[n + 1]) {
                val x = outEdges[i]
                if (to[x] == from[e] || !mayTurn(e, n, x)) continue
                val base = l.cost + atLight + turnCost(e, x, timed)
                ends[x]?.let { t ->
                    val c = base + w(x) * t.f + off(t.offM)
                    if (c < best) { best = c; bestPrev = e; bestEnd = t; bestStart = null }
                }
                val c = base + w(x)
                if (c < cost[x]) { cost[x] = c; prev[x] = e; q += Label(c, x) }
            }
        }
        val end = bestEnd ?: return null
        val chain = ArrayList<Int>()
        var e = bestPrev
        while (e >= 0) { chain += e; e = prev[e] }
        chain.reverse()
        val start = bestStart ?: starts.first { it.edge == chain.first() }
        return path(start, chain, end)
    }

    private fun path(s: Snap, chain: List<Int>, t: Snap): RoadPath {
        fun at(e: Int, f: Double) = TrackPoint(lat[from[e]] + (lat[to[e]] - lat[from[e]]) * f, lon[from[e]] + (lon[to[e]] - lon[from[e]]) * f, 0)
        val pts = arrayListOf(at(s.edge, s.f))
        if (chain.isEmpty()) {
            pts += at(t.edge, t.f)
            return RoadPath(pts, meters[s.edge] * (t.f - s.f), seconds[s.edge] * (t.f - s.f))
        }
        var m = 0.0; var sec = 0.0
        val all = chain + t.edge
        for ((i, e) in all.withIndex()) {
            val part = when (i) { 0 -> 1 - s.f; all.lastIndex -> t.f; else -> 1.0 }
            m += meters[e] * part; sec += seconds[e] * part
            if (i > 0) { sec += turnCost(all[i - 1], e, true); if (signal[from[e]]) sec += SIGNAL_S }
            pts += at(e, if (i == all.lastIndex) t.f else 1.0)
        }
        return RoadPath(pts, m, sec)
    }

    private fun mayTurn(e: Int, node: Int, x: Int): Boolean {
        val here = turns[node]?.filter { it.fromWay == way[e] } ?: return true
        if (here.any { !it.only && it.toWay == way[x] }) return false
        val only = here.filter { it.only }
        return only.isEmpty() || only.any { it.toWay == way[x] } || way[x] == way[e]
    }

    /** Seconds (or metres) a real turn costs, so a zigzag through side streets does not look free. */
    private fun turnCost(e: Int, x: Int, timed: Boolean): Double {
        if (mode == Mode.WALK) return 0.0
        var d = abs(bearing(e) - bearing(x))
        if (d > PI) d = 2 * PI - d
        return if (d < PI / 4) 0.0 else if (timed) TURN_S else TURN_M
    }

    private fun bearing(e: Int) = atan2((lon[to[e]] - lon[from[e]]) * cos(lat[from[e]] * PI / 180), lat[to[e]] - lat[from[e]])

    /** The pieces of street by a point: the nearest and any almost as near (the other side of an avenue). */
    private fun snap(p: TrackPoint): List<Snap> {
        val kx = 111_195.0 * cos(p.lat * PI / 180); val ky = 111_195.0
        val hits = ArrayList<Snap>()
        for (e in from.indices) {
            val ax = (lon[from[e]] - p.lon) * kx; val ay = (lat[from[e]] - p.lat) * ky
            val bx = (lon[to[e]] - p.lon) * kx - ax; val by = (lat[to[e]] - p.lat) * ky - ay
            val len2 = bx * bx + by * by
            val f = if (len2 == 0.0) 0.0 else (-(ax * bx + ay * by) / len2).coerceIn(0.0, 1.0)
            val dx = ax + f * bx; val dy = ay + f * by
            val d = sqrt(dx * dx + dy * dy)
            if (d <= SNAP_MAX_M) hits += Snap(e, f, d)
        }
        val min = hits.minOfOrNull { it.offM } ?: return emptyList()
        return hits.filter { it.offM <= min + SNAP_SLACK_M }
    }

    companion object {
        private const val SIGNAL_S = 10.0
        private const val TURN_S = 5.0
        private const val TURN_M = 15.0
        private const val SNAP_MAX_M = 300.0
        private const val SNAP_SLACK_M = 40.0
        private const val OFF_TRACK = 6.0
        private const val FOLLOW_M = 45.0
        private const val FOLLOW_SHARE = 0.85

        @Serializable
        private class Member(val type: String = "", val ref: Long = 0, val role: String = "")

        @Serializable
        private class Element(
            val type: String = "", val id: Long = 0, val lat: Double = 0.0, val lon: Double = 0.0,
            val nodes: LongArray = LongArray(0), val tags: Map<String, String> = emptyMap(), val members: List<Member> = emptyList(),
        )

        @Serializable
        private class Answer(val elements: List<Element> = emptyList(), val remark: String? = null)

        private val json = Json { ignoreUnknownKeys = true }

        /** Builds the graph from Overpass answers. Throws on an answer cut short (its "remark" says so). */
        @OptIn(ExperimentalSerializationApi::class)
        fun build(mode: Mode, tiles: Sequence<InputStream>): RoadGraph {
            val index = HashMap<Long, Int>()
            val lat = Doubles(); val lon = Doubles()
            val lights = HashSet<Int>()
            val ways = LinkedHashMap<Long, Element>()
            val rels = HashMap<Long, Element>()
            for (stream in tiles) {
                val a = stream.use { json.decodeFromStream(Answer.serializer(), it) }
                require(a.remark == null || "error" !in a.remark) { "incomplete tile" }
                for (e in a.elements) when (e.type) {
                    "node" -> if (e.id !in index) {
                        index[e.id] = lat.size
                        if (e.tags["highway"] == "traffic_signals") lights += lat.size
                        lat += e.lat; lon += e.lon
                    }
                    "way" -> ways.putIfAbsent(e.id, e)
                    "relation" -> rels.putIfAbsent(e.id, e)
                }
            }
            val from = ArrayList<Int>(); val to = ArrayList<Int>(); val m = ArrayList<Float>(); val s = ArrayList<Float>(); val id = ArrayList<Long>()
            for (w in ways.values) {
                val rule = RoadRules.of(mode, w.tags) ?: continue
                for (i in 1 until w.nodes.size) {
                    val a = index[w.nodes[i - 1]] ?: continue
                    val b = index[w.nodes[i]] ?: continue
                    if (a == b) continue
                    val d = Geo.distanceM(lat[a], lon[a], lat[b], lon[b]).toFloat()
                    val sec = (d / rule.mps).toFloat()
                    if (rule.forward) { from += a; to += b; m += d; s += sec; id += w.id }
                    if (rule.backward) { from += b; to += a; m += d; s += sec; id += w.id }
                }
            }
            val turns = HashMap<Int, MutableList<Turn>>()
            if (mode != Mode.WALK) for (r in rels.values) {
                val kind = r.tags["restriction"] ?: continue
                if (kind == "no_u_turn") continue // never turns back anyway
                if (mode == Mode.BIKE && "bicycle" in r.tags["except"].orEmpty()) continue
                val f = r.members.filter { it.role == "from" && it.type == "way" }
                val t = r.members.filter { it.role == "to" && it.type == "way" }
                val via = r.members.singleOrNull { it.role == "via" && it.type == "node" } ?: continue
                val n = index[via.ref] ?: continue
                for (x in f) for (y in t) turns.getOrPut(n) { ArrayList(2) } += Turn(x.ref, y.ref, kind.startsWith("only_"))
            }
            return RoadGraph(
                lat.toArray(), lon.toArray(), BooleanArray(lat.size) { it in lights }, from.toIntArray(), to.toIntArray(),
                m.toFloatArray(), s.toFloatArray(), id.toLongArray(), turns, mode,
            )
        }

        private class Doubles {
            private var a = DoubleArray(4096)
            var size = 0; private set
            operator fun plusAssign(v: Double) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
            operator fun get(i: Int) = a[i]
            fun toArray() = a.copyOf(size)
        }
    }
}

/** Who may use a street, in which direction and how fast (without traffic), from its OpenStreetMap tags. */
internal class RoadRules(val mps: Double, val forward: Boolean, val backward: Boolean) {
    companion object {
        private val CAR_KMH = mapOf(
            "motorway" to 110, "trunk" to 90, "primary" to 45, "secondary" to 40, "tertiary" to 35,
            "unclassified" to 35, "residential" to 25, "living_street" to 12,
        )
        private val CLOSED = setOf("no", "private", "agricultural", "forestry", "delivery", "emergency", "military")
        private val BIKE_KMH = mapOf(
            "cycleway" to 17, "primary" to 16, "secondary" to 16, "tertiary" to 16, "unclassified" to 16, "residential" to 16,
            "living_street" to 13, "service" to 13, "track" to 12, "path" to 12, "pedestrian" to 6, "footway" to 5,
        )

        fun of(mode: Mode, t: Map<String, String>): RoadRules? {
            val kind = t["highway"]?.removeSuffix("_link") ?: return null
            if (t["area"] == "yes") return null
            return when (mode) {
                Mode.CAR -> car(kind, t)
                Mode.BIKE -> bike(kind, t)
                Mode.WALK -> walk(kind, t)
                else -> null
            }
        }

        private fun car(kind: String, t: Map<String, String>): RoadRules? {
            val base = CAR_KMH[kind] ?: return null
            // The most specific tag decides.
            val access = t["motorcar"] ?: t["motor_vehicle"] ?: t["vehicle"] ?: t["access"]
            if (access in CLOSED) return null
            val limit = limitKmh(t["maxspeed"])
            var kmh = when {
                limit == null -> base.toDouble()
                base <= 35 -> minOf(base.toDouble(), limit * 0.9)
                else -> limit * 0.9
            }
            if (access == "destination" || access == "customers") kmh /= 4 // allowed to arrive, not to cut through
            val (f, b) = direction(t, kind == "motorway")
            return RoadRules(kmh / 3.6, f, b)
        }

        private fun bike(kind: String, t: Map<String, String>): RoadRules? {
            var kmh = (BIKE_KMH[kind] ?: return null).toDouble()
            val own = t["bicycle"]
            if ((own ?: t["vehicle"] ?: t["access"]) in CLOSED) return null
            if ((kind == "footway" || kind == "pedestrian") && (own == "yes" || own == "designated")) kmh = 13.0
            val (f, b) = direction(t, false)
            val against = t["oneway:bicycle"] == "no" || t["cycleway"].orEmpty().startsWith("opposite")
            return RoadRules(kmh / 3.6, f || against, b || against)
        }

        private fun walk(kind: String, t: Map<String, String>): RoadRules? {
            if (kind == "motorway" || (kind == "trunk" && t["sidewalk"] in setOf(null, "no", "none"))) return null
            val own = t["foot"]
            if ((own ?: t["access"]) in CLOSED) return null
            if (kind == "cycleway" && own == null) return null
            return RoadRules((if (kind == "steps") 2.2 else 4.8) / 3.6, forward = true, backward = true)
        }

        private fun direction(t: Map<String, String>, implied: Boolean): Pair<Boolean, Boolean> = when (t["oneway"]) {
            "yes", "true", "1" -> true to false
            "-1", "reverse" -> false to true
            "no" -> true to true
            else -> if (implied || t["junction"] == "roundabout" || t["junction"] == "circular") true to false else true to true
        }

        private fun limitKmh(v: String?): Double? {
            val n = v?.trim()?.substringBefore(' ')?.toDoubleOrNull() ?: return null
            return (if ("mph" in v) n * 1.609 else n).takeIf { it >= 5 }
        }
    }
}
