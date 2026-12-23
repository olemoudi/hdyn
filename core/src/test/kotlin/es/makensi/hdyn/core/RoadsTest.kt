package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.roads.MapAdvice
import es.makensi.hdyn.core.roads.MapCheck
import es.makensi.hdyn.core.roads.MapChecks
import es.makensi.hdyn.core.roads.RoadGraph
import es.makensi.hdyn.core.roads.RoadPlan
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class RoadsTest {
    /** Streets written by hand, as Overpass would answer. */
    private class Osm {
        private val out = ArrayList<String>()
        private val ids = HashMap<Pair<Double, Double>, Long>()
        private var way = 1000L
        fun node(lat: Double, lon: Double, tags: String = ""): Long = ids.getOrPut(lat to lon) {
            val id = ids.size + 1L
            out += """{"type":"node","id":$id,"lat":$lat,"lon":$lon${if (tags.isEmpty()) "" else ""","tags":{$tags}"""}}"""
            id
        }
        fun way(tags: String, vararg p: Pair<Double, Double>): Long {
            val n = p.map { node(it.first, it.second) }
            out += """{"type":"way","id":${++way},"nodes":[${n.joinToString(",")}],"tags":{$tags}}"""
            return way
        }
        fun turn(kind: String, from: Long, via: Long, to: Long) {
            out += """{"type":"relation","id":${++way},"tags":{"type":"restriction","restriction":"$kind"},"members":[{"type":"way","ref":$from,"role":"from"},{"type":"node","ref":$via,"role":"via"},{"type":"way","ref":$to,"role":"to"}]}"""
        }
        fun graph(mode: Mode) = RoadGraph.build(mode, sequenceOf(json().byteInputStream()))
        fun json(extra: String = "") = """{"version":0.6,"elements":[${out.joinToString(",")}]$extra}"""
    }

    // A block about 1.1 km high and 850 m wide: A bottom left, C top right.
    private val a = 40.40 to -3.70; private val b = 40.41 to -3.70; private val c = 40.41 to -3.69; private val d = 40.40 to -3.69
    private val res = """"highway":"residential""""
    private fun pt(p: Pair<Double, Double>) = TrackPoint(p.first, p.second, 0)
    private fun passes(track: List<TrackPoint>, p: Pair<Double, Double>) = track.any { Geo.distanceM(it.lat, it.lon, p.first, p.second) < 20 }

    @Test
    fun `one-way streets, closed streets and forbidden turns are respected`() {
        val start = 40.401 to -3.70; val end = 40.41 to -3.691
        val open = Osm().apply { way(res, a, b); way(res, b, c) }.graph(Mode.CAR)
        assertTrue(passes(open.fastest(pt(start), pt(end))!!.points, b))

        val against = Osm().apply { way("""$res,"oneway":"yes"""", b, a); way(res, b, c); way(res, a, d); way(res, d, c) }
        assertTrue(passes(against.graph(Mode.CAR).fastest(pt(start), pt(end))!!.points, d), "goes round by D")
        assertTrue(passes(against.graph(Mode.WALK).fastest(pt(start), pt(end))!!.points, b), "on foot the one-way does not count")

        val closed = Osm().apply { way(res, a, b); way("""$res,"access":"private"""", b, c); way(res, a, d); way(res, d, c) }.graph(Mode.CAR)
        assertNull(closed.fastest(pt(start), pt(b))?.takeIf { it.meters > 1_200 })
        val turn = Osm().apply { val ab = way(res, a, b); val bc = way(res, b, c); way(res, a, d); way(res, d, c); turn("no_right_turn", ab, node(b.first, b.second), bc) }.graph(Mode.CAR)
        assertTrue(passes(turn.fastest(pt(start), pt(end))!!.points, d), "the forbidden turn is avoided")
    }

    @Test
    fun `the fastest and the shortest way can differ`() {
        val m = 40.405 to -3.695
        val g = Osm().apply {
            way(""""highway":"living_street"""", a, m, c)
            way(""""highway":"trunk","maxspeed":"90"""", a, b, c)
        }.graph(Mode.CAR)
        assertTrue(passes(g.shortest(pt(a), pt(c))!!.points, m))
        assertTrue(passes(g.fastest(pt(a), pt(c))!!.points, b))
    }

    @Test
    fun `an answer cut short is refused`() {
        val cut = Osm().apply { way(res, a, b) }.json(""","remark":"runtime error: Query timed out"""")
        assertThrows(IllegalArgumentException::class.java) { RoadGraph.build(Mode.CAR, sequenceOf(cut.byteInputStream())) }
        assertThrows(IllegalArgumentException::class.java) { RoadGraph.build(Mode.CAR, sequenceOf("<html>busy</html>".byteInputStream())) }
    }

    @Test
    fun `requests carry only grid corners, and long trips stay bounded`() {
        val track = listOf(TrackPoint(40.43127, -3.70341, 0), TrackPoint(40.46518, -3.64022, 900))
        val tiles = RoadPlan.tiles(Mode.CAR, track)!!
        assertTrue(tiles.size in 2..16, "${tiles.size}")
        for (t in tiles) {
            val box = Regex("""\((-?\d+\.\d\d),(-?\d+\.\d\d),(-?\d+\.\d\d),(-?\d+\.\d\d)\)""").find(t.query())
            assertNotNull(box, t.query())
            for (v in box!!.groupValues.drop(1)) assertEquals(0, Math.round(v.toDouble() * 100) % 5, "on the grid: $v")
            assertFalse("43127" in t.query() || "70341" in t.query())
        }
        val far = RoadPlan.tiles(Mode.CAR, listOf(TrackPoint(40.43, -3.70, 0), TrackPoint(40.95, -4.12, 3600)))
        assertTrue(far != null && far.size <= RoadPlan.MAX_TILES, "${far?.size}")
        assertNull(RoadPlan.tiles(Mode.CAR, listOf(TrackPoint(40.43, -3.70, 0), TrackPoint(41.65, -0.88, 9000))))
        assertNull(RoadPlan.tiles(Mode.TRANSIT, track))
    }

    // ── End to end: the simulator's commuter, and a road they never took ─────────
    private val zone = ZoneId.of("Europe/Madrid")
    private val k: Knowledge by lazy { Simulator.run(Simulator.generate(LocalDate.of(2026, 3, 2), 42, zone).first, zone).first }
    private fun line(p: List<Simulator.P>): Array<Pair<Double, Double>> {
        val t = es.makensi.hdyn.core.roads.Corridor.resample(p.map { TrackPoint(it.lat, it.lon, 0) }, 300.0)
        return t.map { it.lat to it.lon }.toTypedArray()
    }

    private fun city(direct: Boolean) = Osm().apply {
        val road = """"highway":"primary","maxspeed":"50""""
        way(road, *line(Simulator.CAR_A)); way(road, *line(Simulator.CAR_B))
        if (direct) way(road, *line(listOf(Simulator.HOME, Simulator.WORK)))
    }

    private fun advice(direct: Boolean): Pair<MapAdvice, MapCheck> {
        val now = k.trips.maxOf { it.end } + 3_600_000
        val routes = Routes.of(k, zone)
        val job = MapChecks.due(routes, emptyList(), now).first { it.variant.mode == Mode.CAR }
        val check = MapChecks.check(job, city(direct).graph(Mode.CAR), now)
        assertEquals(MapCheck.Status.OK, check.status)
        // Looked up once: not due again until the streets may have changed.
        assertTrue(MapChecks.due(routes, listOf(check), now + 86_400_000).none { it.route.key == check.routeKey })
        assertTrue(MapChecks.due(routes, listOf(check), now + 30 * 86_400_000L).none { it.route.key == check.routeKey })
        return MapAdvice.of(job.route, check)!! to check
    }

    @Test
    fun `a direct road never taken is suggested, timed at the user's own pace`() {
        val (adv, check) = advice(direct = true)
        val best = adv.best
        assertNotNull(best)
        assertTrue(best!!.savedS in 120..check.ownRealS / 2, "saves ${best.savedS} of ${check.ownRealS}s")
        assertTrue(check.ownRealS > check.ownModelS, "the real commute is slower than the empty map")
        assertTrue(check.fastest!!.track.length < 1_000)
        assertTrue(TrackCodec.decode(check.fastest!!.track).size >= 2)
        val insights = Insights.of(k, Routes.of(k, zone), zone, map = listOf(adv))
        assertTrue(insights.any { it is Insight.MapRoute })
    }

    @Test
    fun `a better way already travelled is left to real times, not to the map`() {
        assertNull(advice(direct = false).first.best)
    }

    @Test
    fun `a trip that does not fit the streets is not judged`() {
        val now = k.trips.maxOf { it.end }
        val job = MapChecks.due(Routes.of(k, zone), emptyList(), now).first { it.variant.mode == Mode.CAR }
        val g = Osm().apply { way(""""highway":"primary"""", *line(listOf(Simulator.HOME, Simulator.WORK))) }.graph(Mode.CAR)
        val c = MapChecks.check(job, g, now)
        assertEquals(MapCheck.Status.NO_MATCH, c.status)
        assertNull(MapAdvice.of(job.route, c))
        assertEquals(MapCheck.Status.TOO_FAR, MapChecks.check(job, null, now).status)
    }
}
