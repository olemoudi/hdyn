package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Trials
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.model.TrialOutcome
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrialsTest {
    private val zone = Made.zone
    private fun start(i: Int) = Made.workday(i).atStartOfDay(zone).toInstant().toEpochMilli()
    private val usual = (0 until 20).map { Made.trip("u$it", Made.workday(it), 490.0, 1800 + it % 5 * 30) }
    private fun tries(n: Int, s: Int, from: Int = 20) = (0 until n).map { Made.trip("n$from-$it", Made.workday(from + it), 490.0, s + it % 3 * 30, way = 1) }
    private val trial = Trial("x", "p1", "p2", Mode.CAR, startedAt = start(20), track = Made.track(1, 0))
    private fun know(trips: List<Trip>) = Trials.start(Knowledge(places = listOf(Made.home, Made.work), trips = trips), trial)
    private fun settle(k: Knowledge, day: Int) = Trials.settle(k, Routes.of(k, zone), zone, start(day))

    @Test
    fun `tries are counted by themselves and five give the answer`() {
        val four = know(usual + tries(4, 1400))
        assertEquals(4, Trials.progress(trial, Routes.of(four, zone).single()).tries.size)
        assertSame(four, settle(four, 24))
        val done = settle(know(usual + tries(5, 1400)), 25)
        val t = done.trials.single()
        assertEquals(TrialOutcome.FASTER, t.outcome)
        assertTrue(t.deltaS in 360..480, "${t.deltaS}")
        assertTrue(Insights.of(done, Routes.of(done, zone), zone).first { it.where == Insight.Where.HOME } is Insight.TrialResult)
        assertSame(done, settle(done, 26), "an answer is given once")
    }

    @Test
    fun `slower and alike are said as they are`() {
        assertEquals(TrialOutcome.SLOWER, settle(know(usual + tries(5, 2300)), 25).trials.single().outcome)
        assertEquals(TrialOutcome.SAME, settle(know(usual + tries(5, 1830)), 25).trials.single().outcome)
    }

    @Test
    fun `what a faster way has saved since is added up`() {
        val done = settle(know(usual + tries(5, 1400)), 25)
        val t = done.trials.single()
        assertNull(Trials.saved(t, Routes.of(done, zone).single()))
        val later = done.copy(trips = done.trips + tries(10, 1400, from = 25))
        val s = Trials.saved(t, Routes.of(later, zone).single())!!
        assertEquals(10, s.trips)
        assertEquals(10 * t.deltaS, s.seconds)
    }

    @Test
    fun `a trial never travelled ends, and a new one replaces the one going on`() {
        assertEquals(TrialOutcome.DROPPED, settle(know(usual), 20 + 95).trials.single().outcome)
        val two = Trials.start(know(usual), trial.copy(id = "y", startedAt = start(21)))
        assertEquals(listOf("y"), two.trials.filter { it.endedAt == null }.map { it.id })
    }
}
