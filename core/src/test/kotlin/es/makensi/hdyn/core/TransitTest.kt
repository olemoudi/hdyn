package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.transit.DayType
import es.makensi.hdyn.core.transit.JourneyPlanner
import es.makensi.hdyn.core.transit.Timetable
import es.makensi.hdyn.core.transit.TimetableBuilder
import es.makensi.hdyn.core.transit.TransitAdvice
import es.makensi.hdyn.core.transit.TransitCheck
import es.makensi.hdyn.core.transit.TransitChecks
import es.makensi.hdyn.core.transit.TransitFeed
import es.makensi.hdyn.core.transit.TransitNet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class TransitTest {
    private val today = LocalDate.of(2026, 12, 21) // a Monday
    private val metro = TransitFeed(TransitNet.METRO, emptyList(), frequencies = true)
    private val bus = TransitFeed(TransitNet.EMT, emptyList())

    /** A → B → C on a line; D is across the street from B and leads to E. */
    private val stops = "stop_id,stop_name,stop_lat,stop_lon,location_type\nA,\"PLAZA DE CASTILLA, NORTE\",40.4000,-3.7000,0\nB,B,40.4100,-3.7000,\nC,C,40.4300,-3.7000,\nD,D,40.4105,-3.7000,\nE,E,40.4105,-3.6500,\nX,Door,40.4000,-3.7000,2\n"
    private val always = "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nW,1,1,1,1,1,0,0,20260101,20271231\nS,0,0,0,0,0,1,1,20260101,20271231\n"
    private fun feed(vararg t: Pair<String, String>) = mapOf("stops.txt" to stops, "calendar.txt" to always) + t

    private fun table(vararg feeds: Pair<TransitFeed, Map<String, String>>, day: DayType = DayType.WORKDAY, from: Int = 0, to: Int = 30 * 3600): Timetable =
        TimetableBuilder(day, from, to, today).apply { for ((f, t) in feeds) add(f) { t[it]?.byteInputStream() } }.build()

    private val busFeed = feed(
        "routes.txt" to "\uFEFFroute_id,route_short_name,route_long_name\nr1,1,One\nr2,2,Two\n",
        "trips.txt" to "route_id,service_id,trip_id\nr1,W,t1\nr1,W,t2\nr2,W,t3\nr1,S,t4\n",
        // Out of order, padded with blanks, and one halt without a time.
        "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt1,08:20:00,08:20:00,C,3\nt1,08:05:00,08:05:00,A,1\nt1,08:10:00,08:10:00,B,2  \n" +
            "t2,8:35:00,8:35:00,A,1\nt2,,,B,2\nt2,8:50:00,8:50:00,C,3\nt3,08:16:00,08:16:00,D,1\nt3,08:25:00,08:25:00,E,2\nt4,08:01:00,08:01:00,A,1\nt4,08:02:00,08:02:00,C,2\n",
        // As EMT's: trips already listed one by one; must not multiply them.
        "frequencies.txt" to "trip_id,start_time,end_time,headway_secs\nt1,8:00:00,8:59:59,600\n",
    )

    @Test
    fun `a direct ride and one with a change`() {
        val t = table(bus to busFeed)
        assertEquals(4, t.size) // t1: 2, t2: 1 (B has no time), t3: 1; the weekend's t4 left out
        val p = JourneyPlanner(t, 1.25)
        val direct = p.plan(40.4000, -3.7001, 40.4300, -3.7001, 8 * 3600)!!
        assertEquals("1", t.line[direct.rides.single().trip])
        assertEquals(8 * 3600 + 300, direct.rides[0].dep)
        assertEquals("Plaza de Castilla, Norte", t.stopName[direct.rides[0].from])
        assertTrue(direct.totalS in 1200..1260, "${direct.totalS}")
        val change = p.plan(40.4000, -3.7000, 40.4105, -3.6500, 8 * 3600)!!
        assertEquals(listOf("1", "2"), change.rides.map { t.line[it.trip] })
        assertTrue(change.arrive >= 8 * 3600 + 25 * 60)
        // Just missed it: the next one.
        assertEquals(8 * 3600 + 35 * 60, p.plan(40.4000, -3.7000, 40.4300, -3.7000, 8 * 3600 + 301)!!.rides[0].dep)
        assertNull(p.plan(40.4000, -3.7000, 40.4300, -3.7000, 9 * 3600))
    }

    @Test
    fun `metro patterns repeat, and an expired timetable still serves but says so`() {
        val old = busFeed + mapOf(
            "calendar.txt" to always.replace("20271231", "20260527"),
            "trips.txt" to "route_id,service_id,trip_id\nr1,W,t1\n",
        )
        val t = table(metro to old)
        assertEquals(6 * 2, t.size)
        assertEquals(LocalDate.of(2026, 5, 27), t.expired[TransitNet.METRO])
        assertTrue(t.repeated.all { it })
        assertEquals(listOf(8 * 3600, 8 * 3600 + 300, 8 * 3600 + 600), t.dep.take(3))
    }

    @Test
    fun `a holiday is not taken for an ordinary day`() {
        // Services by date only (Cercanías): the 21st runs one trip, the 22nd two.
        val byDate = busFeed + mapOf(
            "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n",
            "calendar_dates.txt" to "service_id,date,exception_type\nH,20261221,1\nN,20261222,1\n",
            "trips.txt" to "route_id,service_id,trip_id\nr1,H,t1\nr1,N,t2\nr2,N,t3\n",
        )
        assertEquals(setOf("1", "2"), table(bus to byDate).line.toSet())
    }

    private val zone = ZoneId.of("Europe/Madrid")
    private val k by lazy { Simulator.run(Simulator.generate(LocalDate.of(2026, 3, 2), 21, zone).first, zone).first }
    private val routes by lazy { Routes.of(k, zone) }
    private val now by lazy { k.trips.maxOf { it.end } }

    /** An express between home and work, every 5 minutes, that takes [min] minutes. */
    private fun express(min: Int) = mapOf(
        "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nH,HOME,40.4302,-3.7002\nW,WORK,40.4648,-3.6402\n", "calendar.txt" to always,
        "routes.txt" to "route_id,route_short_name\nr,10\n", "trips.txt" to "route_id,service_id,trip_id\nr,W,go\nr,W,back\n",
        "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\ngo,06:00:00,06:00:00,H,1\ngo,06:%02d:00,06:%02d:00,W,2\nback,06:00:00,06:00:00,W,1\nback,06:%02d:00,06:%02d:00,H,2\n".format(min, min, min, min),
        "frequencies.txt" to "trip_id,start_time,end_time,headway_secs\ngo,06:00:00,25:00:00,300\nback,06:00:00,25:00:00,300\n",
    )

    private fun checks(min: Int, missing: Set<TransitNet> = emptySet()): List<TransitCheck> {
        val due = TransitChecks.due(routes, emptyList(), 0, now, zone)
        assertTrue(due.isNotEmpty())
        val f = express(min)
        return TransitChecks.check(due, 1.25, now, LocalDate.of(2026, 3, 23)) { b -> b.add(metro) { f[it]?.byteInputStream() }; missing }
    }

    @Test
    fun `a clearly quicker line is suggested, a slower one is only shown`() {
        val fast = checks(5)
        val c = fast.first { it.day == DayType.WORKDAY }
        assertEquals(TransitCheck.Status.OK, c.status)
        assertEquals("10", c.legs.single().line)
        assertNull(c.better, "no exact hours: nothing to say about the minute")
        val advice = routes.mapNotNull { r -> TransitAdvice.of(r, fast.firstOrNull { it.routeKey == r.key }) }
        val untried = advice.filter { !it.tried }
        assertTrue(untried.isNotEmpty() && untried.all { it.savedS != null && it.savedS!! >= 240 })
        assertTrue(Insights.of(k, routes, zone, transit = advice).any { it is Insight.TransitRoute })

        val slow = checks(40)
        val a = routes.mapNotNull { r -> TransitAdvice.of(r, slow.firstOrNull { it.routeKey == r.key }) }
        assertTrue(a.isNotEmpty() && a.all { it.savedS == null })
        // Without one of the networks the figure is shown but never pushed.
        assertTrue(checks(5, setOf(TransitNet.EMT)).let { m -> routes.mapNotNull { r -> TransitAdvice.of(r, m.firstOrNull { it.routeKey == r.key }) } }.all { it.savedS == null })
    }

    @Test
    fun `nothing is due again for a month, nor within a week of a download`() {
        val done = checks(10)
        val day = 86_400_000L
        assertTrue(TransitChecks.due(routes, done, now, now + 8 * day, zone).isEmpty())
        assertTrue(TransitChecks.due(routes, done, now, now + 31 * day, zone).isNotEmpty())
        assertTrue(TransitChecks.due(routes, emptyList(), now, now + 6 * day, zone).isEmpty())
        assertTrue(TransitChecks.due(routes, emptyList(), now, now + 7 * day, zone).isNotEmpty())
        assertTrue(TransitChecks.keep(List(100) { done[0].copy(routeKey = "$it") }, (0..99).map { "$it" }.toSet()).size <= TransitChecks.MAX_KEPT)
        assertNotNull(routes.firstOrNull { r -> r.variants.any { it.mode == Mode.CAR } })
    }

    @Test
    fun `leaving at another minute is said only with exact hours`() {
        val hourly = busFeed + mapOf(
            "stops.txt" to express(10).getValue("stops.txt"),
            "trips.txt" to "route_id,service_id,trip_id\n" + (0 until 200).joinToString("\n") { "r1,W,g$it\nr1,W,b$it" },
            "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n" + (0 until 200).joinToString("\n") { i ->
                fun at(m: Int) = "%02d:%02d:00".format((300 + m) / 60, (300 + m) % 60)
                // Every 25 minutes: some wait is certain, so some other minute is better.
                "g$i,${at(i * 25)},${at(i * 25)},H,1\ng$i,${at(i * 25 + 8)},${at(i * 25 + 8)},W,2\nb$i,${at(i * 25)},${at(i * 25)},W,1\nb$i,${at(i * 25 + 8)},${at(i * 25 + 8)},H,2"
            },
        )
        val c = TransitChecks.check(TransitChecks.due(routes, emptyList(), 0, now, zone), 1.25, now, LocalDate.of(2026, 3, 23)) { b -> b.add(bus) { hourly[it]?.byteInputStream() }; emptySet() }
        assertTrue(c.any { it.better != null }, c.toString())
        assertTrue(c.mapNotNull { it.better }.all { it.savedS >= 300 && it.minute in 0..1439 })
    }
}
