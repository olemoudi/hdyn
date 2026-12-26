package es.makensi.hdyn.core

import es.makensi.hdyn.core.battery.BatteryCost
import es.makensi.hdyn.core.battery.BatteryCost.Day
import es.makensi.hdyn.core.battery.DrainSampler
import es.makensi.hdyn.core.battery.PowerLevel
import org.junit.jupiter.api.Assertions.assertTrue
import es.makensi.hdyn.core.battery.DrainSampler.Sample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate

class BatteryCostTest {
    private val today = LocalDate.of(2026, 12, 20)

    @Test
    fun `an hour of gps is its current plus the resting cost, over the capacity`() {
        val d = Day(today, gpsS = 3600, active = true)
        assertEquals((BatteryCost.GPS_MA + BatteryCost.REST_MAH_PER_DAY) / 3500 * 100, BatteryCost.estimatePct(d, 3500.0), 1e-9)
        assertEquals(0.0, BatteryCost.estimatePct(Day(today), 3500.0))
    }

    @Test
    fun `power levels are ordered and stay discreet`() {
        val low = BatteryCost.worstDayPct(PowerLevel.LOW, 4500.0)
        val mid = BatteryCost.worstDayPct(PowerLevel.MEDIUM, 4500.0)
        val high = BatteryCost.worstDayPct(PowerLevel.HIGH, 4500.0)
        assertTrue(low < mid && mid < high)
        assertTrue(high < 3.0, "even High stays under 3 % a day: $high")
    }

    @Test
    fun `average over complete active days, max with its day, today apart`() {
        val days = listOf(
            Day(today, gpsS = 600, active = true),
            Day(today.minusDays(1), gpsS = 3600, active = true),
            Day(today.minusDays(2), gpsS = 1200, active = true),
            Day(today.minusDays(3)), // before install: not in the average
        )
        val s = BatteryCost.summarize(days, today, 4500.0)
        val y = BatteryCost.estimatePct(days[1], 4500.0)
        val y2 = BatteryCost.estimatePct(days[2], 4500.0)
        assertEquals((y + y2) / 2, s.avgPct, 1e-9)
        assertEquals(2, s.days)
        assertEquals(y, s.maxPct, 1e-9)
        assertEquals(today.minusDays(1), s.maxDay)
        assertEquals(BatteryCost.estimatePct(days[0], 4500.0), s.todayPct, 1e-9)
    }

    @Test
    fun `phone drain is normalised to a day of unplugged time and needs six hours`() {
        val few = listOf(Day(today, drainTenths = 50, observedS = 5 * 3600L, active = true))
        assertNull(BatteryCost.summarize(few, today, 4500.0).phonePctPerDay)
        val enough = listOf(Day(today, drainTenths = 60, observedS = 12 * 3600L, active = true))
        assertEquals(12.0, BatteryCost.summarize(enough, today, 4500.0).phonePctPerDay!!, 1e-9)
    }

    @Test
    fun `charging never counts as drain`() {
        val h = 3600_000L
        assertEquals(DrainSampler.Interval(h, 20, 3600), DrainSampler.between(Sample(0, 800, false), Sample(h, 780, false)))
        assertNull(DrainSampler.between(Sample(0, 800, true), Sample(h, 780, false)), "plugged at the start")
        assertNull(DrainSampler.between(Sample(0, 800, false), Sample(h, 780, true)), "plugged at the end")
        assertNull(DrainSampler.between(Sample(0, 700, false), Sample(h, 780, false)), "charged in between")
        assertNull(DrainSampler.between(Sample(0, 800, false), Sample(4 * h, 700, false)), "gap may hide a charge")
        assertNull(DrainSampler.between(null, Sample(h, 780, false)))
    }

    @Test
    fun percentagesFollowTheLocaleOfTheScreenAndLogsKeepThePoint() {
        assertEquals("0,7", BatteryCost.fmt(0.7, java.util.Locale.forLanguageTag("es-ES")))
        assertEquals("0.7", BatteryCost.fmt(0.7))
        assertEquals("12", BatteryCost.fmt(12.3, java.util.Locale.forLanguageTag("es-ES")))
    }
}
