package es.makensi.hdyn.core

import es.makensi.hdyn.core.geo.GeoLinks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeoLinksTest {
    private fun point(text: String): GeoLinks.Point {
        val p = GeoLinks.parse(text)
        assertTrue(p is GeoLinks.Point, "no point in: $text → $p")
        return p as GeoLinks.Point
    }

    private fun assertAt(lat: Double, lon: Double, p: GeoLinks.Point) {
        assertEquals(lat, p.lat, 1e-6)
        assertEquals(lon, p.lon, 1e-6)
    }

    @Test
    fun `geo uri with and without query`() {
        assertAt(40.4168, -3.7038, point("geo:40.4168,-3.7038"))
        assertAt(40.4168, -3.7038, point("geo:40.4168,-3.7038?z=17"))
        val q = point("geo:0,0?q=40.4168,-3.7038(Puerta del Sol)")
        assertAt(40.4168, -3.7038, q)
        assertEquals("Puerta del Sol", q.label)
    }

    @Test
    fun `google urls prefer the place over the camera`() {
        assertAt(40.41, -3.70, point("https://www.google.com/maps/place/Bar/@40.5,-3.9,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d40.41!4d-3.70"))
        assertAt(40.5, -3.9, point("https://www.google.com/maps/@40.5,-3.9,15z"))
        assertAt(40.4168, -3.7038, point("https://maps.google.com/?q=40.4168,-3.7038"))
        assertAt(40.4168, -3.7038, point("https://www.google.com/maps/search/?api=1&query=40.4168%2C-3.7038"))
    }

    @Test
    fun `osm apple and bare coordinates`() {
        assertAt(40.4168, -3.7038, point("https://www.openstreetmap.org/?mlat=40.4168&mlon=-3.7038#map=17/40.4/-3.7"))
        assertAt(40.4, -3.7, point("https://www.openstreetmap.org/#map=17/40.4/-3.7"))
        assertAt(40.4168, -3.7038, point("https://maps.apple.com/?ll=40.4168,-3.7038&q=Pin"))
        assertAt(40.416775, -3.70379, point("40.416775, -3.703790"))
        assertAt(40.416775, -3.70379, point("Mi sitio\n40.416775,-3.703790"))
    }

    @Test
    fun `shared text keeps the name as a suggestion`() {
        val p = point("Café Comercial\nGlorieta de Bilbao, 7, Madrid\nhttps://www.google.com/maps/place/x/data=!3d40.4295!4d-3.7022")
        assertAt(40.4295, -3.7022, p)
        assertEquals("Café Comercial", p.label)
    }

    @Test
    fun `short links are recognised, not resolved`() {
        val p = GeoLinks.parse("Dropped pin\nhttps://maps.app.goo.gl/AbCdEf123")
        assertTrue(p is GeoLinks.ShortLink)
        assertEquals("https://maps.app.goo.gl/AbCdEf123", (p as GeoLinks.ShortLink).url)
        assertTrue(GeoLinks.isShortLink("https://goo.gl/maps/xyz"))
        assertTrue(!GeoLinks.isShortLink("http://maps.app.goo.gl/xyz"))
        assertTrue(!GeoLinks.isShortLink("https://evil.example/maps.app.goo.gl"))
    }

    @Test
    fun `nothing that is not a point`() {
        assertEquals(GeoLinks.Nothing, GeoLinks.parse("Calle Mayor 3, 28013"))
        assertEquals(GeoLinks.Nothing, GeoLinks.parse("geo:0,0"))
        assertEquals(GeoLinks.Nothing, GeoLinks.parse("95.0, 10.0"))
        assertEquals(GeoLinks.Nothing, GeoLinks.parse(""))
        assertEquals(GeoLinks.Nothing, GeoLinks.parse("version 1.2, 3.4.5"))
    }
}
