package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Stats
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.model.Trip
import java.time.LocalDate
import java.time.ZoneId

/** Hand-made trips and routes, for tests about numbers rather than detection. */
object Made {
    val zone: ZoneId = ZoneId.of("Europe/Madrid")
    val home = Place("p1", 40.43, -3.70, anchor = true, kind = PlaceKind.HOME)
    val work = Place("p2", 40.46, -3.64, anchor = true, kind = PlaceKind.WORK)

    /** Two streets apart: [way] shifts the middle of the track 1.5 km. */
    fun track(way: Int, durationS: Int) = TrackCodec.encode(
        listOf(
            TrackPoint(home.lat, home.lon, 0), TrackPoint(home.lat + 0.014 * way, (home.lon + work.lon) / 2, durationS / 2), TrackPoint(work.lat, work.lon, durationS),
        ),
    )

    fun trip(id: String, day: LocalDate, minute: Double, durationS: Int, mode: Mode = Mode.CAR, way: Int = 0, back: Boolean = false): Trip {
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli() + (minute * 60_000).toLong()
        val (a, b) = if (back) work to home else home to work
        return Trip(
            id = id, start = start, end = start + durationS * 1000L, fromLat = a.lat, fromLon = a.lon, toLat = b.lat, toLon = b.lon,
            fromPlace = a.id, toPlace = b.id, distanceM = 9_000, track = track(way, durationS), legs = listOf(Leg(mode, 0, durationS, 9_000)), mode = mode,
        )
    }

    fun route(vararg ways: List<Trip>): Route {
        val vs = ways.filter { it.isNotEmpty() }.mapIndexed { i, l ->
            Variant("v$i", l.first().mode, l, l, Stats.of(l.map { it.durationS }), null, 'A' + i, 9_000)
        }
        return Route(home, work, vs, Routes.compare(vs, zone))
    }

    /** The [i]-th working day from Monday 5 January 2026. */
    fun workday(i: Int): LocalDate = LocalDate.of(2026, 1, 5).plusDays((i / 5 * 7 + i % 5).toLong())
}
