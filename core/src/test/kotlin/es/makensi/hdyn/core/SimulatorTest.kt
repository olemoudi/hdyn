package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.places.Places
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

/** Six synthetic weeks through the real engine: what the user would see after a month and a half. */
class SimulatorTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val sim by lazy { Simulator.generate(LocalDate.of(2026, 3, 2), 42, zone) }
    private val k: Knowledge by lazy { Simulator.run(sim.first, zone).first }

    private fun near(lat: Double, lon: Double, p: Simulator.P) = Geo.distanceM(lat, lon, p.lat, p.lon) < 200

    @Test
    fun `every planned trip is found once, with its duration`() {
        val plan = sim.second
        assertEquals(plan.size, k.trips.size, "trips: ${k.trips.size} planned: ${plan.size}")
        for ((p, t) in plan.zip(k.trips.sortedBy { it.start })) {
            assertTrue(near(t.fromLat, t.fromLon, p.from) && near(t.toLat, t.toLon, p.to), "ends of ${t.id}")
            assertTrue(kotlin.math.abs(t.start - p.departure) <= 3 * 60_000, "start of ${t.id} off by ${(t.start - p.departure) / 1000}s")
        }
    }

    @Test
    fun `car, metro and walking are told apart`() {
        val plan = sim.second
        val byWay = plan.zip(k.trips.sortedBy { it.start }).groupBy({ it.first.way }, { it.second.mode })
        fun share(way: Simulator.Way, mode: Mode) = byWay[way]!!.count { it == mode }.toDouble() / byWay[way]!!.size
        assertTrue(share(Simulator.Way.CAR_A, Mode.CAR) >= 0.9, "car A ${byWay[Simulator.Way.CAR_A]}")
        assertTrue(share(Simulator.Way.CAR_B, Mode.CAR) >= 0.9, "car B ${byWay[Simulator.Way.CAR_B]}")
        assertTrue(share(Simulator.Way.METRO, Mode.TRANSIT) >= 0.9, "metro ${byWay[Simulator.Way.METRO]}")
        assertTrue(share(Simulator.Way.WALK, Mode.WALK) >= 0.9, "walk ${byWay[Simulator.Way.WALK]}")
    }

    @Test
    fun `home and work are learnt without being told, and guessed for what they are`() {
        val home = Places.match(k.places, Simulator.HOME.lat, Simulator.HOME.lon)
        val work = Places.match(k.places, Simulator.WORK.lat, Simulator.WORK.lon)
        assertNotNull(home); assertNotNull(work)
        assertTrue(home!!.visits >= 20 && work!!.visits >= 20)
        assertEquals(PlaceKind.HOME, Places.guessKind(home, k.places))
        assertEquals(PlaceKind.WORK, Places.guessKind(work!!, k.places))
    }

    @Test
    fun `the commute splits into its three ways and the faster car route is called out`() {
        // Twenty weeks: a two-minute difference takes that long to be sure of.
        val k = Simulator.run(Simulator.generate(LocalDate.of(2026, 1, 5), 140, zone).first, zone).first
        val routes = Routes.of(k, zone)
        val home = Places.match(k.places, Simulator.HOME.lat, Simulator.HOME.lon)!!
        val toWork = routes.first { it.from.id == home.id && it.to.id != home.id && near(it.to.lat, it.to.lon, Simulator.WORK) }
        assertEquals(3, toWork.variants.size, toWork.variants.joinToString { "${it.mode} ${it.trips.size}" })
        val c = toWork.comparisons.first { it.faster.mode == Mode.CAR && it.slower.mode == Mode.CAR }
        assertTrue(c.consistent, "car B vs A: ${c.medianDeltaS}s p=${c.probability}")
        val insights = Insights.of(k, routes, zone)
        assertTrue(insights.any { it is Insight.FasterVariant })
    }

    @Test
    fun `an anchor set later takes over the learnt place and keeps its trips`() {
        val learnt = Places.match(k.places, Simulator.HOME.lat, Simulator.HOME.lon)!!
        val anchored = KnowledgeOps.upsertAnchor(k, Place(id = "p999", lat = Simulator.HOME.lat, lon = Simulator.HOME.lon, radiusM = 150, name = "Casa", kind = PlaceKind.HOME))
        val trips = anchored.trips.count { it.fromPlace == "p999" || it.toPlace == "p999" }
        assertEquals(k.trips.count { it.fromPlace == learnt.id || it.toPlace == learnt.id }, trips)
    }

    @Test
    fun `teaching one trip's mode relabels the same way's trips`() {
        val car = k.trips.first { it.mode == Mode.CAR }
        val taught = KnowledgeOps.setUserMode(k, car.id, Mode.TRANSIT)
        val same = KnowledgeOps.similar(taught, car)
        assertTrue(same.isNotEmpty())
        assertTrue(same.all { it.effectiveMode == Mode.TRANSIT })
    }
}
