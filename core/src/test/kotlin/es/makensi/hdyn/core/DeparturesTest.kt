package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Departures
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Yearly
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.exp

class DeparturesTest {
    private val zone = Made.zone
    private fun ms(i: Int, minute: Int) = Made.workday(i).atStartOfDay(zone).toInstant().toEpochMilli() + minute * 60_000L

    private fun commuter(days: Int, seed: Long = 3, skip: (Int) -> Boolean = { false }): Knowledge {
        val r = Random(seed)
        val trips = ArrayList<Trip>()
        for (i in 0 until days) {
            if (skip(i)) continue
            val s = (1800 * exp(r.nextGaussian() * 0.15)).toInt()
            trips += Made.trip("a$i", Made.workday(i), 485 + r.nextDouble() * 20, s)
            trips += Made.trip("b$i", Made.workday(i), 1080 + r.nextDouble() * 20, s, back = true)
        }
        return Knowledge(places = listOf(Made.home, Made.work), trips = trips)
    }

    private fun next(k: Knowledge, i: Int, minute: Int, here: String?, targets: Map<String, Int> = emptyMap()) =
        Departures.next(k, Routes.of(k, zone), zone, ms(i, minute), here, targets)

    @Test
    fun `leaving when told arrives in time about 9 times out of 10`() {
        var inTime = 0
        val n = 2000
        for (s in 0 until n) {
            val r = Random(s.toLong())
            fun duration(minute: Double) = (1800 * exp(r.nextGaussian() * 0.15) + (minute - 485).coerceIn(0.0, 30.0) * 12).toInt()
            val trips = (0 until 30).map { i -> val m = 470 + r.nextDouble() * 50; Made.trip("t$i", Made.workday(i), m, duration(m)) }
            val l = Departures.leave(Made.route(trips), Made.workday(30), zone, ms(30, 0), target = 540)!!
            assertTrue(l.nineInTen)
            if (l.leaveMinute * 60 + duration(l.leaveMinute.toDouble()) <= 540 * 60) inTime++
        }
        val share = inTime.toDouble() / n
        println("in time: $share")
        assertTrue(share in 0.86..0.97, "in time $share")
    }

    @Test
    fun `few trips give a time but no odds, fewer give nothing`() {
        fun leave(n: Int) = Departures.leave(Made.route((0 until n).map { Made.trip("t$it", Made.workday(it), 490.0, 1800 + it * 60) }), Made.workday(n), zone, ms(n, 0), 540)
        assertNull(leave(4))
        val six = leave(6)!!
        assertFalse(six.nineInTen)
        assertEquals(540 - 35, six.leaveMinute, "the slowest so far")
        assertTrue(leave(9)!!.nineInTen)
    }

    @Test
    fun `the next trip is this morning's, then tomorrow's, and never home's unless asked`() {
        val k = commuter(20)
        val morning = next(k, 20, 7 * 60, "p1")!!
        assertEquals(Made.workday(20), morning.day)
        assertEquals("p2", morning.route.to.id)
        assertFalse(morning.arriveByUser)
        assertNull(next(k, 20, 11 * 60, "p1"), "late this morning: nothing")
        // Day 20 is a Monday; at work in the afternoon, the next is Tuesday morning's.
        assertEquals(Made.workday(21), next(k, 20, 16 * 60, "p2")!!.day)
        val home = next(k, 20, 16 * 60, "p2", mapOf("p2>p1" to 19 * 60))!!
        assertEquals("p1", home.route.to.id)
        assertTrue(home.arriveByUser && home.leaveMinute in 17 * 60..18 * 60 + 40)
        assertNull(next(k, 24, 20 * 60, "p1"), "Friday evening: no commute tomorrow")
    }

    @Test
    fun `the day worked from home is not expected`() {
        val k = commuter(30, skip = { it % 5 == 4 })
        assertNull(next(k, 34, 7 * 60, "p1"), "Friday")
        assertNotNull(next(k, 33, 7 * 60, "p1"), "Thursday")
    }

    @Test
    fun `a route's year counts its trips and its waits`() {
        val trips = (0 until 60).map { i ->
            Made.trip("t$i", Made.workday(i), 490.0, 2400, Mode.TRANSIT).copy(legs = listOf(Leg(Mode.WALK, 0, 300, 400), Leg(Mode.WAIT, 300, 600, 0), Leg(Mode.TRANSIT, 600, 2400, 8_000)))
        }
        val c = Yearly.cost(Made.route(trips), ms(60, 0))!!
        assertTrue(c.movingS / 3600 in 155..185, "${c.movingS / 3600} h")
        assertEquals(c.movingS / 8, c.waitingS)
        assertNull(Yearly.cost(Made.route(trips.take(6)), ms(6, 0)), "a week is not a year")
    }
}
