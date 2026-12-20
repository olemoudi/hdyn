package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Summaries
import es.makensi.hdyn.core.demo.Simulator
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
