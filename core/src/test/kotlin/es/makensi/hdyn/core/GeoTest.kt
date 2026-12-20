package es.makensi.hdyn.core

import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.Simplify
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeoTest {
    @Test
    fun `a track survives encoding to the metre and the second`() {
        val pts = listOf(TrackPoint(40.43001, -3.70002, 0), TrackPoint(40.4312, -3.6987, 75), TrackPoint(-33.5, 151.2, 99_999))
        val back = TrackCodec.decode(TrackCodec.encode(pts))
        assertEquals(pts.size, back.size)
        pts.zip(back).forEach { (a, b) ->
            assertEquals(a.lat, b.lat, 1e-5); assertEquals(a.lon, b.lon, 1e-5); assertEquals(a.tS, b.tS)
        }
    }

    @Test
    fun `distance between two known points`() {
        // Puerta del Sol to Plaza de Cibeles, ~1.25 km.
        val d = Geo.distanceM(40.4169, -3.7035, 40.4193, -3.6931)
        assertEquals(920.0, d, 60.0)
    }

    @Test
    fun `douglas peucker keeps corners and drops a straight line's middle`() {
        val line = (0..20).map { TrackPoint(40.0 + it * 0.0001, -3.0, it) } + TrackPoint(40.002, -2.99, 30)
        val s = Simplify.douglasPeucker(line, 5.0)
        assertEquals(3, s.size)
        assertTrue(s.first() == line.first() && s.last() == line.last())
    }
}
