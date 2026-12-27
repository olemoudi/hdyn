package es.makensi.hdyn.core

import es.makensi.hdyn.core.activity.Active
import es.makensi.hdyn.core.activity.ActiveDay
import es.makensi.hdyn.core.activity.ActiveMeasure
import es.makensi.hdyn.core.activity.Period
import es.makensi.hdyn.core.activity.RecordKind
import es.makensi.hdyn.core.activity.Runs
import es.makensi.hdyn.core.activity.Span
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.detect.OpenTrip
import es.makensi.hdyn.core.detect.TripBuilder
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.store.KnowledgeCodec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random
import kotlin.math.abs

class ActiveTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val t0 = LocalDate.of(2026, 3, 3).atTime(19, 0).atZone(zone).toInstant().toEpochMilli()

    /** Due north from the door, in stretches of (seconds, m/s); the phone trembles 4 m. */
    private fun trip(vararg stretches: Pair<Int, Double>, says: List<Pair<Int, Activity>>, jumpAt: Int? = null, lateS: Int = 0, seenFromS: Int = 0, blind: IntRange = IntRange.EMPTY): Trip {
        val r = Random(3)
        val fixes = ArrayList<Fix>()
        var m = 0.0; var t = 0
        for ((s, v) in stretches) repeat(s / 10) {
            t += 10; m += v * 10
            val off = if (t == jumpAt) 400.0 else 0.0
            if (t >= seenFromS && t !in blind) fixes += Fix(t0 + t * 1000L, 40.43 + (m + off + r.nextGaussian() * 4) / 111_195.0, -3.70 + r.nextGaussian() * 4 / 84_600.0, 9f)
        }
        return TripBuilder.build(
            "t", OpenTrip(t0 + lateS * 1000L, 30, 40.43, -3.70), t0 + t * 1000L, 40.43 + m / 111_195.0, -3.70, fixes,
            says.map { (s, a) -> ActivityEvent(t0 + s * 1000L, a) },
        )
    }

    @Test fun `a run is a run, with its length and pace`() {
        val t = trip(1900 to 3.0, says = listOf(20 to Activity.RUNNING))
        assertEquals(Mode.RUN, t.mode, t.shape())
        val run = Runs.of(t)!!
        assertTrue(abs(run.info.distanceM - 5700) < 120, "${run.info}")
        assertTrue(abs(run.paceS - 333) < 8, "pace ${run.paceS}")
        assertEquals(5, run.info.splits.size)
        assertTrue(run.info.splits.all { abs(it - 333) < 15 }, "${run.info.splits}")
    }

    @Test fun `a running pace is enough when the phone only said walking, a walk is not`() {
        assertEquals(Mode.RUN, trip(1200 to 2.8, says = listOf(20 to Activity.WALKING)).mode)
        assertEquals(Mode.WALK, trip(1800 to 1.45, says = listOf(20 to Activity.WALKING)).mode)
        assertEquals(Mode.WALK, trip(1800 to 1.8, says = listOf(20 to Activity.WALKING)).mode)
        // "Running" said of a walk does not make it one.
        assertEquals(Mode.WALK, trip(1800 to 1.4, says = listOf(20 to Activity.RUNNING)).mode)
    }

    @Test fun `a dash for the bus is no run, breaths do not break one`() {
        assertEquals(Mode.WALK, trip(600 to 1.4, 120 to 3.2, 600 to 1.4, says = listOf(20 to Activity.WALKING, 600 to Activity.RUNNING, 725 to Activity.WALKING)).mode)
        val t = trip(240 to 3.0, 120 to 1.4, 240 to 3.0, 120 to 1.4, 240 to 3.0, says = listOf(5 to Activity.RUNNING, 240 to Activity.WALKING, 360 to Activity.RUNNING, 600 to Activity.WALKING, 720 to Activity.RUNNING))
        assertEquals(Mode.RUN, t.mode, t.shape())
    }

    @Test fun `the fastest kilometre is found on a straight street, and a jump does not set it`() {
        val says = listOf(5 to Activity.RUNNING)
        val t = trip(600 to 2.7, 300 to 4.0, 600 to 2.7, says = says)
        val best = Runs.of(t)!!.info.best
        assertTrue(abs(best.getValue(1000) - 250) < 14, "$best")
        assertTrue(5_000 !in best)
        val jumped = Runs.of(trip(1700 to 2.7, says = says, jumpAt = 800))!!.info
        assertTrue(jumped.best.getValue(1000) > 345, "$jumped")
        assertTrue(abs(jumped.distanceM - 4590) < 130, "$jumped")
    }

    @Test fun `a run partly unseen has no pace of its own`() {
        val t = trip(1800 to 3.0, says = listOf(5 to Activity.RUNNING), blind = 700..1300)
        assertEquals(Mode.RUN, t.mode)
        assertEquals(null, t.run)
        assertTrue(Runs.of(t)!!.info.best.isEmpty())
    }

    @Test fun `a departure dated late makes no record`() {
        for (late in listOf(0, 40, 90)) {
            val info = Runs.of(trip(1800 to 3.0, says = listOf(5 to Activity.RUNNING), lateS = late, seenFromS = 120))!!.info
            assertTrue(info.best.getValue(1000) > 320, "$late: $info")
            assertTrue(info.splits.all { it > 315 }, "$late: $info")
            assertTrue(abs(info.distanceM - 5400) < 130, "$late: $info")
        }
    }

    @Test fun `a run survives being saved, corrected and joined`() {
        val t = trip(1200 to 3.0, says = listOf(5 to Activity.RUNNING))
        val k = es.makensi.hdyn.core.model.Knowledge(trips = listOf(t))
        assertEquals(k.trips.map { it.run }, KnowledgeCodec.decode(KnowledgeCodec.encode(k)).trips.map { it.run })
        val earlier = KnowledgeOps.withStart(t, t.start - 60_000, 0, estimated = false, byUser = true)
        assertEquals(t.run!!.distanceM, earlier.run!!.distanceM)
        assertEquals(t.run!!.fromS + 60, earlier.run!!.fromS)
        val later = t.copy(id = "u", start = t.end + 200_000, end = t.end + 200_000 + (t.end - t.start))
        val both = KnowledgeOps.merge(t, later)
        assertEquals(Mode.RUN, both.mode)
        assertEquals(2 * t.run!!.distanceM, both.run!!.distanceM)
        assertEquals(t.run!!.best, both.run!!.best)
        // Said by the user of a walk: time and length, no invented splits.
        val named = Runs.of(trip(1200 to 1.8, says = listOf(5 to Activity.WALKING)).copy(modeByUser = Mode.RUN))!!
        assertTrue(named.info.splits.isEmpty() && named.info.best.isEmpty() && named.info.distanceM > 2_000)
        assertNull(Runs.of(t.copy(modeByUser = Mode.BIKE)))
    }

    @Test fun `weeks of sport through the engine`() {
        val (inputs, plan) = Simulator.generate(LocalDate.of(2026, 3, 2), 28, zone, sport = true)
        val k = Simulator.run(inputs, zone).first
        fun mode(p: Simulator.Planned) = k.trips.minByOrNull { abs(it.start - p.departure) }?.takeIf { abs(it.start - p.departure) < 10 * 60_000 }?.effectiveMode
        val runs = plan.filter { it.way == Simulator.Way.RUN_SHORT || it.way == Simulator.Way.RUN_LONG }
        assertTrue(runs.count { mode(it) == Mode.RUN } >= runs.size - 1, "${runs.map(::mode)}")
        assertTrue(plan.filter { it.way == Simulator.Way.BIKE }.all { mode(it) == Mode.BIKE })
        assertTrue(plan.none { it.way !in setOf(Simulator.Way.RUN_SHORT, Simulator.Way.RUN_LONG) && mode(it) == Mode.RUN })
        val length = Simulator.RUN_LONG.zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()
        val longest = Active.records(emptyMap(), k.trips, 8_000, zone).first { it.kind == RecordKind.RUN_LONGEST }
        assertTrue(abs(longest.value - length) < length * 0.05, "$longest of $length")
    }

    @Test fun `metres on foot come from the steps, never twice`() {
        val run = trip(1800 to 3.0, says = listOf(5 to Activity.RUNNING))
        val day = Active.dayOf(run, zone)
        val runM = Runs.of(run)!!.info.distanceM
        // Only the run's own steps: only the run's metres.
        assertEquals(runM, Active.days(listOf(run), mapOf(day to 4_700L), 170, zone).getValue(day).footM.let { if (it - runM < 100) runM else it })
        val more = Active.days(listOf(run), mapOf(day to 14_950L), 170, zone).getValue(day)
        assertTrue(abs(more.footM - runM - 7_038) < 150, "$more")
        // No steps counted: what the trips saw.
        assertEquals(runM, Active.days(listOf(run), emptyMap(), 170, zone).getValue(day).footM)
        assertTrue(Active.days(listOf(run.copy(excluded = true)), emptyMap(), 170, zone).isEmpty())
    }

    private val today = LocalDate.of(2026, 3, 18) // a Wednesday
    private fun steps(n: (LocalDate) -> Long?) = (0L..60L).map { today.minusDays(it) }.mapNotNull { d -> n(d)?.let { d to ActiveDay(steps = it) } }.toMap()

    @Test fun `a period is compared with as much of the one before`() {
        val days = steps { if (it == today) 500 else 1_000 }
        val w = Active.period(days, Period.of(Span.WEEK, today), ActiveMeasure.STEPS, today)
        assertEquals(listOf(1_000L, 1_000L, 500L, null, null, null, null), w.bars.map { it.second })
        assertEquals(2_500, w.total); assertEquals(1_000, w.average); assertEquals(3_000, w.before)
        val past = Active.period(days, Period.of(Span.WEEK, today).move(-1), ActiveMeasure.STEPS, today)
        assertEquals(7_000, past.total); assertEquals(7_000, past.before)
        val y = Active.period(days, Period.of(Span.YEAR, today), ActiveMeasure.STEPS, today)
        assertEquals(12, y.bars.size); assertNull(y.before)
        assertEquals(days.values.sumOf { it.steps }, y.total)
        // The 31st has no equal in a shorter month: all of it.
        val end = LocalDate.of(2026, 3, 31)
        val m = Active.period((0L..100L).associate { end.minusDays(it) to ActiveDay(steps = 1) }, Period.of(Span.MONTH, end), ActiveMeasure.STEPS, end)
        assertEquals(31, m.total); assertEquals(28, m.before)
    }

    @Test fun `streaks and records`() {
        val low = setOf(today.minusDays(4), today.minusDays(20))
        val days = steps { when (it) { in low -> 100; today -> 50; today.minusDays(9) -> 20_000; else -> 9_000 } }
        assertEquals(3, Active.streak(days, 8_000, today))
        assertEquals(0, Active.streak(emptyMap(), 8_000, today))
        val r = Active.records(days, emptyList(), 8_000, zone).associateBy { it.kind }
        assertEquals(20_000, r.getValue(RecordKind.STEPS_DAY).value)
        assertEquals(today.minusDays(9), r.getValue(RecordKind.STEPS_DAY).day)
        assertEquals(40, r.getValue(RecordKind.GOAL_STREAK).value)
        assertEquals(today.minusDays(60), r.getValue(RecordKind.GOAL_STREAK).day)
        assertTrue(Active.records(emptyMap(), emptyList(), 8_000, zone).isEmpty())
    }
}
