package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.*
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Trip
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ExploreTest {
    private val zone = Made.zone
    private val today = LocalDate.of(2026, 12, 27)
    private fun run(trips: List<Trip>, v: TripView) = Explore.run(trips, v, zone, today)
    private fun trip(id: String, day: String, minute: Int, min: Int, mode: Mode = Mode.CAR, back: Boolean = false) =
        Made.trip(id, LocalDate.parse(day), minute.toDouble(), min * 60, mode, back = back)

    private val trips = listOf(
        trip("a", "2026-01-12", 480, 20), // Monday, winter
        trip("b", "2026-07-13", 490, 30, Mode.TRANSIT), // Monday, summer
        trip("c", "2026-07-18", 1410, 40), // Saturday, 23:30
        trip("d", "2026-12-21", 1080, 25, back = true), // Monday, winter
        trip("e", "2026-12-22", 30, 10, back = true).copy(excluded = true), // Tuesday, 00:30
    )

    @Test fun `each filter keeps its trips`() {
        fun ids(v: TripView) = run(trips, v).trips.map { it.id }.sorted().joinToString("")
        assertEquals("abcde", ids(TripView()))
        assertEquals("abc", ids(TripView(place = "p1", direction = Direction.LEAVING)))
        assertEquals("de", ids(TripView(place = "p1", direction = Direction.ARRIVING)))
        assertEquals("de", ids(TripView(place = "p2", other = "p1", direction = Direction.LEAVING)))
        assertEquals("", ids(TripView(place = "p1", other = "p9")))
        assertEquals("b", ids(TripView(modes = setOf(Mode.TRANSIT))))
        assertEquals("abd", ids(TripView(days = setOf(1))))
        assertEquals("ade", ids(TripView(seasons = setOf(Season.WINTER))))
        assertEquals("ce", ids(TripView(fromMinute = 1380, toMinute = 60)))
        assertEquals("ab", ids(TripView(fromMinute = 480, toMinute = 1080)))
        assertEquals("de", ids(TripView(lastDays = 30)))
        assertEquals("bc", ids(TripView(fromDay = LocalDate.of(2026, 7, 13).toEpochDay(), toDay = LocalDate.of(2026, 7, 18).toEpochDay())))
    }

    @Test fun `groups add up, leave out the excluded and keep their order`() {
        for (by in GroupBy.entries) {
            val e = run(trips, TripView(groupBy = by, measure = Measure.COUNT, splitByMode = true))
            assertEquals(4, e.groups.sumOf { it.value!! }, "$by")
            if (by != GroupBy.MODE) assertEquals(4, e.groups.flatMap { it.parts }.sumOf { it.value!! }, "$by")
        }
        assertEquals(listOf("1", "6"), run(trips, TripView(groupBy = GroupBy.WEEKDAY)).groups.map { it.key })
        assertEquals(listOf("2026-12", "2026-07", "2026-01"), run(trips, TripView(groupBy = GroupBy.MONTH)).groups.map { it.key })
        assertEquals("p1>p2", run(trips, TripView()).groups.first().key)
        assertEquals(2, run(trips, TripView()).routes)
    }

    @Test fun `a time stands only on timed trips, a count on all`() {
        val late = trips + trip("f", "2026-07-20", 480, 90).copy(startUncertaintyS = 900)
        val v = TripView(place = "p1", direction = Direction.LEAVING)
        val typical = run(late, v).groups.single()
        assertEquals(30 * 60, typical.value)
        assertEquals(3, typical.basis(Measure.TYPICAL))
        assertEquals(4, run(late, v.copy(measure = Measure.COUNT)).groups.single().value)
        assertEquals((20 + 30 + 40 + 90) * 60, run(late, v.copy(measure = Measure.TOTAL)).groups.single().value)
        assertNull(run(late.takeLast(1), v).groups.single().value)
    }

    @Test fun `narrowing to a group finds exactly its trips`() {
        val many = (0 until 200).map { i -> trip("t$i", "2026-01-01", (i * 97) % 1440, 20, if (i % 3 == 0) Mode.BIKE else Mode.CAR).let { t -> t.copy(start = t.start + i * 86_400_000L * 2, end = t.end + i * 86_400_000L * 2) } }
        for (by in GroupBy.entries - GroupBy.ROUTE) {
            for (v in listOf(TripView(groupBy = by), TripView(groupBy = by, fromMinute = 510, toMinute = 1100, days = setOf(1, 6)), TripView(groupBy = by, fromMinute = 1330, toMinute = 200, lastDays = 300)))
                for (g in run(many, v).groups) assertEquals(g.trips, run(many, Explore.narrow(v, g.key)!!).trips, "$by ${g.key}")
        }
    }

    @Test fun `seasons turn round in the south`() {
        assertEquals(listOf(Season.WINTER, Season.WINTER, Season.SPRING, Season.SUMMER, Season.AUTUMN, Season.WINTER),
            listOf(1, 2, 3, 8, 11, 12).map { Explore.season(LocalDate.of(2026, it, 1), south = false) })
        assertEquals(Season.SUMMER, Explore.season(LocalDate.of(2026, 1, 1), south = true))
        assertEquals(Season.SPRING, Explore.season(LocalDate.of(2026, 10, 1), south = true))
    }

    @Test fun `a view survives being saved, and an older one still opens`() {
        val v = TripView("p1", "p2", Direction.LEAVING, setOf(Mode.CAR), setOf(1, 5), setOf(Season.AUTUMN), 400, 600, null, 1, 2, GroupBy.HOUR, Measure.MARGIN, true, true)
        assertEquals(v, Json.decodeFromString(TripView.serializer(), Json.encodeToString(TripView.serializer(), v)))
        assertEquals(TripView(), Json.decodeFromString(TripView.serializer(), "{}"))
    }

    @Test fun `the map draws one line a way and frames the usual ones`() {
        val usual = (0 until 20).map { Made.trip("u$it", Made.workday(it), 480.0, 1200) }
        val other = (0 until 5).map { Made.trip("o$it", Made.workday(it), 900.0, 1200, way = 3) }
        val once = Made.trip("x", Made.workday(30), 600.0, 9000).copy(toPlace = null)
        val all = usual + other + once
        val routes = Routes.of(Knowledge(places = listOf(Made.home, Made.work), trips = all), zone)
        val lines = Explore.lines(all, routes, everyTrip = false)
        assertEquals(listOf(20, 5, 1), lines.map { it.count })
        assertEquals("p1>p2", lines[0].routeKey)
        assertEquals("u19", lines[0].trip.id)
        assertNull(lines[2].routeKey)
        assertEquals(2, Explore.framed(lines).size)
        assertEquals(26, Explore.lines(all, routes, everyTrip = true).size)
        assertTrue(Explore.framed(emptyList()).isEmpty())
    }

    @Test fun `places gone to on several days ask for a name, the most used first`() {
        val gym = Place("p3", 40.40, -3.70, visits = 3)
        val once = Place("p4", 40.41, -3.70, visits = 2)
        val named = Place("p5", 40.42, -3.70, visits = 9, name = "Bar")
        fun go(id: String, day: Int, to: Place, stayH: Int) = Made.trip(id, Made.workday(day), 600.0, 600).copy(toPlace = to.id).let { t ->
            listOf(t, Made.trip("$id-back", Made.workday(day), 610.0 + stayH * 60, 600, back = true).copy(fromPlace = to.id))
        }
        val k = Knowledge(
            places = listOf(Made.home, Made.work, once, gym, named),
            trips = go("a", 0, gym, 2) + go("b", 1, gym, 1) + go("c", 2, once, 8) + go("d", 3, named, 1) + go("e", 4, named, 1),
        )
        val now = k.trips.maxOf { it.end }
        val s = Naming.suggestions(k, zone, now)
        assertEquals(listOf("p3"), s.map { it.place?.id })
        assertEquals(3 * 3600L, s[0].timeS)
        assertEquals(2, s[0].visits)
        assertEquals("p1", s[0].near?.place?.id)
        assertTrue(Naming.suggestions(k, zone, now, setOf("name:p3")).isEmpty())
        assertTrue(Naming.suggestions(k, zone, now + 200 * 86_400_000L).isEmpty())
    }
}
