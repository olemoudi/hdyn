package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.detect.OpenTrip
import es.makensi.hdyn.core.detect.TripBuilder
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DepartureTest {
    private val lat0 = 40.43
    private val lon0 = -3.70
    private fun north(m: Double) = lat0 + m / 111_320.0
    private val min = 60_000L

    /** A walk first seen 400 m out at minute 30, then 1.3 m/s for 6 minutes. */
    private val walk = (0..24).map { Fix(30 * min + it * 15_000L, north(400.0 + it * 19.5), lon0, 8f) }

    @Test
    fun `a trip built from a late-noticed walk is timed by its pace and counts`() {
        val open = OpenTrip(25 * min, 30 * 60, lat0, lon0, seenAt = 0)
        val t = TripBuilder.build("t1", open, 36 * min, walk.last().lat, lon0, walk, emptyList())
        assertTrue(t.startEstimated)
        assertTrue(Routes.timed(t), "doubt ${t.startUncertaintyS}s: counts again")
    }

    @Test
    fun `stored trips are re-timed once from their track, and the user can set the departure`() {
        val pts = listOf(TrackPoint(lat0, lon0, 0)) + walk.map { TrackPoint(it.lat, it.lon, ((it.t - 25 * min) / 1000).toInt()) }
        val old = Trip(
            id = "t1", start = 25 * min, end = 36 * min, startUncertaintyS = 30 * 60, fromLat = lat0, fromLon = lon0,
            toLat = walk.last().lat, toLon = lon0, distanceM = 870, track = TrackCodec.encode(pts),
            legs = listOf(Leg(Mode.WALK, 0, 11 * 60, 870)), mode = Mode.WALK,
        )
        val k = KnowledgeOps.refineStoredStarts(Knowledge(trips = listOf(old)))
        val t = k.trips.single()
        assertTrue(t.startEstimated && Routes.timed(t))
        assertEquals((30 - 5.1) * min.toDouble(), t.start.toDouble(), 20_000.0)
        // The track keeps its clock times: the first real fix is still at minute 30.
        assertEquals(30 * min, t.start + TrackCodec.decode(t.track)[1].tS * 1000L)
        assertEquals(t, KnowledgeOps.refineStoredStarts(k).trips.single(), "once only")

        val set = KnowledgeOps.setStart(k, "t1", 22 * min).trips.single()
        assertEquals(22 * min.toDouble(), set.start.toDouble(), 1_000.0)
        assertEquals(0, set.startUncertaintyS)
        assertTrue(set.startByUser)
        assertFalse(set.startEstimated)
        assertEquals(30 * min, set.start + TrackCodec.decode(set.track)[1].tS * 1000L)
    }
}
