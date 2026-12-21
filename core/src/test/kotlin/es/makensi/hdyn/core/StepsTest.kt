package es.makensi.hdyn.core

import es.makensi.hdyn.core.steps.Steps
import es.makensi.hdyn.core.steps.Steps.Reading
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class StepsTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val day = LocalDate.of(2026, 12, 21)
    private fun at(d: LocalDate, h: Double) = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 3_600_000).toLong()

    @Test
    fun `steps are the counter's increase, a reboot restarts it`() {
        val a = Reading(at(day, 8.0), 10_000, bootCount = 5)
        assertEquals(0, Steps.delta(null, a), "the first reading is only a baseline")
        assertEquals(1_200, Steps.delta(a, Reading(at(day, 9.0), 11_200, 5)))
        assertEquals(300, Steps.delta(a, Reading(at(day, 9.0), 300, 6)), "rebooted: counted since boot")
        assertEquals(300, Steps.delta(a, Reading(at(day, 9.0), 300, 5)), "counter went back without a boot count")
        assertEquals(0, Steps.delta(a, a))
    }

    @Test
    fun `steps across midnight are shared by time`() {
        val s = Steps.spread(at(day, 23.0), at(day.plusDays(1), 1.0), 1_000, zone)
        assertEquals(mapOf(day to 500L, day.plusDays(1) to 500L), s)
        assertEquals(mapOf(day to 700L), Steps.spread(at(day, 9.0), at(day, 10.0), 700, zone))
        val long = Steps.spread(at(day, 12.0), at(day.plusDays(2), 12.0), 4_000, zone)
        assertEquals(4_000L, long.values.sum())
        assertEquals(3, long.size)
    }

    @Test
    fun `the statistics panel adds up`() {
        // Six weeks: weekdays 8,000, Saturdays 12,000, Sundays 4,000; today (a Monday) 3,000 so far.
        val first = day.minusDays(42)
        val perDay = HashMap<LocalDate, Long>()
        var d = first
        while (d < day) {
            perDay[d] = when (d.dayOfWeek) { java.time.DayOfWeek.SATURDAY -> 12_000L; java.time.DayOfWeek.SUNDAY -> 4_000L; else -> 8_000L }
            d = d.plusDays(1)
        }
        perDay[day] = 3_000
        val s = es.makensi.hdyn.core.steps.StepStats.of(perDay, day)
        assertEquals(3_000, s.today)
        assertEquals(42, s.days)
        assertEquals(8_000, s.weekdaysAvg)
        assertEquals(8_000, s.weekendAvg)
        assertEquals(12_000, s.byWeekday[java.time.DayOfWeek.SATURDAY])
        assertEquals(8_000, s.avg7)
        assertEquals(perDay.values.sum(), s.allTime)
        assertEquals(3_000, s.thisWeek, "Monday: only today")
        assertEquals(12_000, s.bestDay!!.second)
        assertEquals(56_000, s.bestWeek!!.second)
        assertEquals(30, s.last30.size)
        assertEquals(day, s.last30.last().first)
        assertEquals(12, s.months.size)
        assertEquals(perDay.filterKeys { java.time.YearMonth.from(it) == java.time.YearMonth.from(day) }.values.sum(), s.months.last().total)
        assertEquals(null, es.makensi.hdyn.core.steps.StepStats.of(mapOf(day to 100L), day).avgAll, "no complete day yet")
    }
}
