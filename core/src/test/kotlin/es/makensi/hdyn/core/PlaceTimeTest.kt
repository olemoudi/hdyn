package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.PlaceTime
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Spots
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Stop
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.places.Places
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class PlaceTimeTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val h = 3_600_000L
    private val monday = LocalDate.of(2026, 11, 2)
    private fun at(day: Long, hour: Double) = monday.plusDays(day).atStartOfDay(zone).toInstant().toEpochMilli() + (hour * h).toLong()

    private fun trip(id: String, from: String, to: String, start: Long, min: Int = 15, stops: List<Stop> = emptyList()) = Trip(
        id = id, start = start, end = start + min * 60_000L, fromLat = 40.0, fromLon = -3.0, toLat = 40.01, toLon = -3.0,
        fromPlace = from, toPlace = to, distanceM = 3000, track = "", legs = emptyList(), mode = Mode.CAR, stops = stops,
    )

    private val home = Place("p1", 40.0, -3.0, visits = 50, anchor = true)
    private val gym = Place("p2", 40.02, -3.0, visits = 12)
    private val bakery = Place("p3", 40.03, -3.0, visits = 9)

    @Test
    fun `stays come from the trips, the current one counts up to now`() {
        val trips = listOf(trip("a", "p1", "p2", at(0, 18.0)), trip("b", "p2", "p1", at(0, 19.75)))
        val k = Knowledge(places = listOf(home, gym), trips = trips)
        val stays = PlaceTime.stays(k, now = at(1, 8.0), currentPlace = "p1")
        assertEquals(listOf("p2", "p1"), stays.map { it.placeId })
        assertEquals(90 * 60L, stays[0].durationS) // 18:15 → 19:45
        assertEquals(at(1, 8.0), stays[1].end)
        // An arrival somewhere and a departure from somewhere else is a gap, not a stay.
        val gap = Knowledge(places = listOf(home, gym), trips = listOf(trip("a", "p1", "p2", at(0, 18.0)), trip("b", "p1", "p2", at(1, 9.0))))
        assertEquals(emptyList<Any>(), PlaceTime.stays(gap, at(2, 0.0)).filter { it.placeId == "p2" && it.end == at(1, 9.0) })
    }

    @Test
    fun `weekly time, average and usual hours for a place`() {
        val k = Simulator.run(Simulator.generate(LocalDate.of(2026, 1, 5), 42, zone).first, zone).first
        val now = k.trips.maxOf { it.end }
        val stats = PlaceTime.stats(k, zone, now)
        val work = Places.match(k.places, Simulator.WORK.lat, Simulator.WORK.lon)!!
        val w = stats.getValue(work.id)
        assertTrue(w.averageWeekS!! in 30 * 3600L..50 * 3600L, "work ~8–9 h a weekday: ${w.averageWeekS!! / 3600} h")
        assertTrue(w.arriveMinute!! in 8 * 60..10 * 60, "arrives in the morning: ${w.arriveMinute}")
        assertTrue(w.leaveMinute!! in 16 * 60..19 * 60, "leaves in the afternoon: ${w.leaveMinute}")
        assertEquals(PlaceTime.WEEKS, w.weeksS.size)
    }

    @Test
    fun `a place where much time goes, or one visited often, is suggested`() {
        // Gym: 3 times a week, 1.5 h. Bakery: 5 times a week, 10 min.
        val trips = ArrayList<Trip>()
        var n = 0
        for (week in 0L until 4) for (d in 0L until 5) {
            val day = week * 7 + d
            if (d % 2 == 0L) { trips += trip("g${n++}", "p1", "p2", at(day, 18.0)); trips += trip("g${n++}", "p2", "p1", at(day, 19.75)) }
            trips += trip("b${n++}", "p1", "p3", at(day, 8.0), min = 5); trips += trip("b${n++}", "p3", "p1", at(day, 8.25), min = 5)
        }
        val k = Knowledge(places = listOf(home, gym, bakery), trips = trips.sortedBy { it.start })
        val now = at(27, 22.0)
        val s = Insights.of(k, Routes.of(k, zone), zone, now = now).filterIsInstance<Insight.SuggestPlace>().associateBy { it.place.id }
        assertTrue(s.getValue("p2").byTime, "gym by time")
        assertFalse(s.getValue("p3").byTime, "bakery by visits")
        assertFalse("p1" in s, "an anchor is never suggested")
    }

    @Test
    fun `a stop made on foot on several days is a spot, a jam or a platform never`() {
        fun day(d: Long, visit: Boolean, lat: Double = 40.05) =
            trip("t$d", "p1", "p2", at(d, 9.0), min = 30, stops = listOf(Stop(lat, -3.0, 600, 420, visit)))
        val errand = Knowledge(places = listOf(home, gym), trips = (0L until 5).map { day(it * 2, visit = true) })
        val now = at(12, 0.0)
        val spots = Spots.frequent(errand, zone, now)
        assertEquals(1, spots.size)
        assertEquals(5, spots[0].days)
        assertTrue(Insights.of(errand, emptyList(), zone, now = now).any { it is Insight.SuggestSpot })

        val jam = Knowledge(places = listOf(home, gym), trips = (0L until 5).map { day(it * 2, visit = false) })
        assertEquals(emptyList<Any>(), Spots.frequent(jam, zone, now))
        val threeDays = Knowledge(places = listOf(home, gym), trips = (0L until 3).map { day(it * 2, visit = true) })
        assertEquals(emptyList<Any>(), Spots.frequent(threeDays, zone, now))
        // Already a place (even one marked "not a place"): not suggested again.
        val known = errand.copy(places = errand.places + Place("p9", 40.05, -3.0, radiusM = 80, ignored = true))
        assertEquals(emptyList<Any>(), Spots.frequent(known, zone, now))
    }

    @Test
    fun `merging keeps where the stop was and whether it was reached on foot`() {
        val a = trip("a", "p1", "x", at(0, 9.0), min = 20).copy(toLat = 40.05, legs = listOf(Leg(Mode.CAR, 0, 900, 5000), Leg(Mode.WALK, 900, 1200, 200)))
        val b = trip("b", "x", "p2", at(0, 9.0) + 28 * 60_000L, min = 10).copy(legs = listOf(Leg(Mode.WALK, 0, 200, 150), Leg(Mode.CAR, 200, 600, 3000)))
        val m = KnowledgeOps.merge(a, b)
        assertEquals(1, m.stops.size)
        assertTrue(m.stops[0].visit)
        assertEquals(40.05, m.stops[0].lat)
        assertEquals(8 * 60, m.stops[0].durationS)
        val jam = KnowledgeOps.merge(a.copy(legs = listOf(Leg(Mode.CAR, 0, 1200, 5000))), b.copy(legs = listOf(Leg(Mode.CAR, 0, 600, 3000))))
        assertFalse(jam.stops[0].visit)
    }
}
