package es.makensi.hdyn.core

import es.makensi.hdyn.core.store.DegreesSerializer
import es.makensi.hdyn.core.crypto.BackupCrypto
import es.makensi.hdyn.core.geo.Simplify
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Reason
import es.makensi.hdyn.core.model.Stop
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.store.BackupPayload
import es.makensi.hdyn.core.store.Retention
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** The backup over the years, for someone who moves a lot, and that nothing in it is lost on the way back. */
class BackupGrowthTest {
    private fun r5(v: Double) = DegreesSerializer.round(v)

    private val zone = Made.zone
    /** Past every stage of [Retention]: from the fifth on, each year adds the same. */
    private val YEARS = 6
    private val first = LocalDate.of(2026, 1, 1)
    private fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Eight trips a day of ~7 km through winding streets, GPS noise included: about twice a busy commuter. */
    private fun day(d: LocalDate, r: Random): List<Trip> = (0 until 8).map { n ->
        val start = ms(d) + (7 + n * 2) * 3_600_000L + r.nextInt(3_000_000)
        val pts = ArrayList<TrackPoint>()
        var lat = 40.40 + r.nextDouble() * 0.1; var lon = -3.75 + r.nextDouble() * 0.1
        var heading = r.nextDouble() * 6.28
        for (i in 0..140) {
            pts += TrackPoint(lat + r.nextGaussian() * 5 / 111_320, lon + r.nextGaussian() * 5 / 85_000, i * 10)
            if (i % 3 == 0) heading += r.nextGaussian() * 0.6
            lat += cos(heading) * 50 / 111_320; lon += sin(heading) * 50 / 85_000
        }
        Trip(
            "t$start", start, start + 1_400_000, startUncertaintyS = r.nextInt(120), fromLat = r5(pts.first().lat), fromLon = r5(pts.first().lon), toLat = r5(lat), toLon = r5(lon),
            fromPlace = "p${r.nextInt(300)}", toPlace = "p${r.nextInt(300)}", distanceM = 7_000 + r.nextInt(900), track = TrackCodec.encode(Simplify.douglasPeucker(pts, 12.0)),
            legs = (0 until 5).map { Leg(if (it % 2 == 0) Mode.WALK else Mode.TRANSIT, it * 280, it * 280 + 280, 900 + r.nextInt(900), r.nextInt(60)) }, mode = Mode.TRANSIT,
            reasons = listOf(Reason.WAITED_BEFORE_VEHICLE, Reason.TRANSFER), stops = listOf(Stop(r5(lat), r5(lon), 300, 200, true)),
        )
    }

    private val places = (0 until 300).map { i ->
        Place("p$i", r5(40.4 + i / 3000.0), -3.7, visits = 5 + i, stayMinutes = 1000L * i, lastSeen = 1, anchor = true, name = "Sitio $i", hourOfWeek = List(168) { (it * i) % 977 })
    }

    @Test
    fun `years of much moving add little more than a megabyte a year`() {
        val r = Random(5)
        var k = Knowledge(places = places)
        val steps = HashMap<String, Long>()
        val sizes = ArrayList<Int>()
        for (y in 0 until YEARS) {
            for (d in 0 until 365) {
                val date = first.plusYears(y.toLong()).plusDays(d.toLong())
                k = k.copy(trips = k.trips + day(date, r).also { steps[date.toString()] = 4_000L + r.nextInt(9_000) })
                if (d % 73 == 72) k = Retention.compact(k, ms(date), zone)
            }
            sizes += BackupPayload(createdAt = 1, appVersion = "t", knowledge = k, steps = steps).encode().size
        }
        println("backup at each year's end, KB: ${sizes.map { it / 1024 }}")
        val growth = listOf(sizes[0]) + sizes.zipWithNext { a, b -> b - a }
        assertTrue(growth.all { it < 2_500_000 }, "growth a year, KB: ${growth.map { it / 1024 }}")
        assertEquals(YEARS * 365 * 8, k.trips.size, "every trip is kept")
    }

    @Test
    fun `everything in a backup comes back`() {
        val r = Random(6)
        val k = Knowledge(
            places = places, trips = (0L until 30).flatMap { day(first.plusDays(it), r) }.mapIndexed { i, t ->
                t.copy(modeByUser = Mode.CAR.takeIf { i % 7 == 0 }, excluded = i % 9 == 0, startByUser = i % 5 == 0, startEstimated = i % 4 == 0, stopsS = i, detail = i % 3)
            },
            variantNames = mapOf("car:x" to "Por la M-30 ñ"), nextPlaceNumber = 301,
            trials = listOf(Trial("x", "p1", "p2", Mode.TRANSIT, 5, track = "abc", label = "6 + 10", endedAt = 9, deltaS = 240)),
        )
        val p = BackupPayload(createdAt = 7, appVersion = "t", knowledge = k, settings = JsonPrimitive("s"), steps = mapOf("2026-01-01" to 5L))
        val back = BackupPayload.decode(BackupCrypto.open(BackupCrypto.seal(p.encode(), "pass ñ", iterations = 1_000), "pass ñ", iterations = 1_000))
        assertEquals(p, back)
        assertEquals(k, KnowledgeOps.restore(back.knowledge, Knowledge(), zone))
        assertEquals(k, KnowledgeOps.restore(back.knowledge, k, zone), "over the same history nothing is doubled")
    }

    @Test
    fun `trips made on the new phone before restoring are kept`() {
        val old = Knowledge(places = listOf(Made.home, Made.work), nextPlaceNumber = 3, trips = (0 until 10).map { Made.trip("o$it", Made.workday(it), 490.0, 1800) })
        val gym = Place("p2", 40.50, -3.60, anchor = true, name = "Gimnasio")
        val fresh = Knowledge(
            places = listOf(Place("p1", Made.home.lat, Made.home.lon, visits = 1), gym), nextPlaceNumber = 3,
            trips = listOf(Made.trip("new", Made.workday(12), 490.0, 1700).copy(fromPlace = "p1", toPlace = "p7")),
        )
        val out = KnowledgeOps.restore(old, fresh, zone)
        assertEquals(11, out.trips.size)
        assertEquals("p1" to "p2", out.trips.last().let { it.fromPlace to it.toPlace }, "linked to the backup's places")
        assertEquals("p3", out.places.single { it.name == "Gimnasio" }.id)
    }
}
