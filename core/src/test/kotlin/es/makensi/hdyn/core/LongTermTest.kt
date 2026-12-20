package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Summaries
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.core.detect.DetectorState
import es.makensi.hdyn.core.detect.Engine
import es.makensi.hdyn.core.detect.MemoryJournal
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class LongTermTest {
    private val zone = ZoneId.of("Europe/Madrid")

    @Test
    fun `a way that got slower over the last month is noticed`() {
        val (inputs, _) = Simulator.generate(LocalDate.of(2026, 1, 5), 110, zone)
        val k = Simulator.run(inputs, zone).first
        val end = k.trips.maxOf { it.end }
        // Roadworks: the last four weeks of car A are five minutes slower.
        val slowFrom = end - 28 * 86_400_000L
        val routes0 = Routes.of(k, zone)
        val carA = routes0.first().variants.first { it.mode == es.makensi.hdyn.core.model.Mode.CAR }
        val ids = carA.trips.map { it.id }.toSet()
        val slowed = k.copy(trips = k.trips.map { t: Trip -> if (t.id in ids && t.start >= slowFrom) t.copy(end = t.end + 5 * 60_000) else t })
        val insights = Insights.of(slowed, Routes.of(slowed, zone), zone, now = end)
        val trend = insights.filterIsInstance<Insight.Trend>().firstOrNull { it.variant.key == carA.key }
        assertTrue(trend != null && trend.deltaS >= 4 * 60, insights.filterIsInstance<Insight.Trend>().joinToString { "${it.variant.key} ${it.deltaS}" })
    }

    @Test
    fun `advice already followed turns into a well done`() {
        val (inputs, _) = Simulator.generate(LocalDate.of(2026, 1, 5), 110, zone)
        val k = Simulator.run(inputs, zone).first
        val routes = Routes.of(k, zone)
        val home = Places.match(k.places, Simulator.HOME.lat, Simulator.HOME.lon)!!
        val toWork = routes.first { it.from.id == home.id && it.to.id != home.id && Geo.distanceM(it.to.lat, it.to.lon, Simulator.WORK.lat, Simulator.WORK.lon) < 300 }
        val win = Insights.fastestWin(toWork)!!
        // The user has been taking the fastest way for the last five weeks: drop the other ways' recent trips.
        val end = k.trips.maxOf { it.end }
        val others = toWork.variants.filter { it.key != win.faster.key }.flatMap { it.trips }.filter { it.start > end - 35 * 86_400_000L }.map { it.id }.toSet()
        val converted = k.copy(trips = k.trips.filter { it.id !in others })
        val after = Insights.of(converted, Routes.of(converted, zone), zone)
        val best = after.filterIsInstance<Insight.AlreadyBest>().firstOrNull { it.route.key == toWork.key }
        assertTrue(best != null && best.positive, after.joinToString { it.id })
        assertTrue(after.none { it is Insight.FasterVariant && it.route.key == toWork.key }, "no advice to do what is already done")

        // Leaving at the good time for the last two months: drop the recent departures on the slower side.
        val d = Insights.of(k, routes, zone).filterIsInstance<Insight.DepartureTime>().first()
        val late = d.variant.trips.filter { t ->
            t.start > end - 60 * 86_400_000L && (Insights.minuteOfDay(t.start, zone) < d.splitMinute) != d.earlierIsFaster
        }.map { it.id }.toSet()
        val punctual = k.copy(trips = k.trips.filter { it.id !in late })
        val good = Insights.of(punctual, Routes.of(punctual, zone), zone).filterIsInstance<Insight.GoodTiming>()
        assertTrue(good.any { it.d.variant.key == d.variant.key }, "GoodTiming for ${d.id}")
    }

    @Test
    fun `the weekly summary adds up the week's trips by mode`() {
        val (inputs, plan) = Simulator.generate(LocalDate.of(2026, 3, 2), 14, zone)
        val k = Simulator.run(inputs, zone).first
        val now = LocalDate.of(2026, 3, 13).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        val s = Summaries.weekly(k, zone, now)
        assertEquals(LocalDate.of(2026, 3, 9), s.thisWeek.monday)
        assertEquals(14, s.thisWeek.trips) // five weekdays there and back, two weekend walks there and back
        assertEquals(s.thisWeek.movingS, s.thisWeek.byMode.values.sum())
        assertTrue(s.averageMovingS != null)
    }

    @Test
    fun `a lap of the block is kept as a loop, a lap of the house is not`() {
        val lat0 = 40.43; val lon0 = -3.70
        fun fix(tMin: Double, northM: Double, eastM: Double = 0.0) =
            Fix((tMin * 60_000).toLong(), lat0 + northM / 111_320.0, lon0 + eastM / 85_000.0, 8f)
        val square = buildList {
            add(fix(0.0, 0.0)); add(fix(0.5, 0.0))
            var t = 1.0
            for (i in 0..10) { add(fix(t, i * 40.0)); t += 0.5 }            // north 400 m
            for (i in 0..10) { add(fix(t, 400.0, i * 40.0)); t += 0.5 }     // east 400 m
            for (i in 0..10) { add(fix(t, 400.0 - i * 40.0, 400.0)); t += 0.5 } // south
            for (i in 0..10) { add(fix(t, 0.0, 400.0 - i * 40.0)); t += 0.5 }   // west, home
            repeat(30) { add(fix(t, 0.0)); t += 0.25 }
        }
        val engine = Engine(MemoryJournal(), zone)
        var s = DetectorState(); var k = Knowledge()
        for (f in square) { val o = engine.onFix(s, k, f); s = o.state; k = o.knowledge }
        assertEquals(1, k.trips.size)
        val t = k.trips.single()
        assertEquals(t.fromPlace, t.toPlace)
        assertTrue(t.distanceM in 1_300..1_800, "distance ${t.distanceM}")
    }
}
