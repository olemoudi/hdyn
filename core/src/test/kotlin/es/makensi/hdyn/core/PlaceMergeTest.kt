package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.SavedView
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.*
import es.makensi.hdyn.core.places.PlaceMerge
import es.makensi.hdyn.core.places.Places
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class PlaceMergeTest {
    private val day = LocalDate.of(2026, 3, 2)
    private fun at(id: String, metres: Double, name: String? = null, anchor: Boolean = false, visits: Int = 1, radius: Int = 120, kind: PlaceKind = PlaceKind.OTHER) =
        Place(id, 40.43 + metres / 111_195.0, -3.70, radiusM = radius, name = name, anchor = anchor, visits = visits, kind = kind, firstSeen = 10, lastSeen = 20)

    @Test
    fun `the rule`() {
        val cafe = at("p1", 0.0, "Cafe", anchor = true, radius = 150)
        assertTrue(Places.same(cafe, at("p2", 75.0, "Bar", anchor = true, radius = 150)))
        assertFalse(Places.same(cafe, at("p2", 110.0, "Square", anchor = true, radius = 150)), "the user's own two, a street apart")
        assertTrue(Places.same(cafe, at("p2", 110.0)), "a learnt one inside both circles")
        assertFalse(Places.same(cafe, at("p2", 130.0)))
        assertFalse(Places.same(cafe, at("p2", 10.0).copy(ignored = true)))
        assertFalse(Places.same(at("p1", 0.0, kind = PlaceKind.HOME, anchor = true), at("p2", 10.0, kind = PlaceKind.WORK, anchor = true)))
    }

    @Test
    fun `everything known of both goes on`() {
        val hours = List(168) { if (it == 5) 60 else 0 }
        val a = at("p1", 0.0, "Home", anchor = true, visits = 10).copy(hourOfWeek = hours, stayMinutes = 60)
        val b = at("p2", 100.0, visits = 4).copy(hourOfWeek = hours, stayMinutes = 60, firstSeen = 5, lastSeen = 30)
        val far = at("p3", 3000.0, visits = 9)
        val trips = listOf(Made.trip("t1", day, 480.0, 900).copy(fromPlace = "p2", toPlace = "p3"), Made.trip("t2", day, 600.0, 900).copy(fromPlace = "p3", toPlace = "p1"))
        val trials = listOf(Trial("x", "p2", "p3", Mode.CAR, 1), Trial("y", "p1", "p2", Mode.CAR, 1))
        val m = PlaceMerge.merge(Knowledge(places = listOf(b, a, far), trips = trips, trials = trials))
        assertEquals(mapOf("p2" to "p1"), m.renamed)
        val p = m.knowledge.places.single { it.id == "p1" }
        assertEquals(a.copy(visits = 14, stayMinutes = 120, firstSeen = 5, lastSeen = 30, hourOfWeek = hours.map { it * 2 }), p)
        assertEquals(listOf("p1" to "p3", "p3" to "p1"), m.knowledge.trips.map { it.fromPlace to it.toPlace })
        assertEquals(listOf("p1" to "p3"), m.knowledge.trials.map { it.from to it.to })
        assertSame(m.knowledge, PlaceMerge.merge(m.knowledge).knowledge, "and once is enough")
    }

    @Test
    fun `what the user has just saved wins, on the record there was`() {
        val old = at("p1", 0.0, "Bar", anchor = true, visits = 7)
        val k = KnowledgeOps.upsertAnchor(Knowledge(places = listOf(old), nextPlaceNumber = 2), at("p2", 40.0, "Parada", anchor = true, visits = 0))
        val m = PlaceMerge.merge(k, saved = "p2", isNew = true)
        val p = m.knowledge.places.single()
        assertEquals("p1", p.id); assertEquals("Parada", p.name); assertEquals(7, p.visits)
        assertEquals(k.places[1].lat, p.lat)
        // An existing one edited keeps its own id: its screen is open.
        val edited = PlaceMerge.merge(k, saved = "p2", isNew = false)
        assertEquals("p2", edited.knowledge.places.single().id)
        // Saved without a name: the one there was.
        val unnamed = k.copy(places = listOf(old, k.places[1].copy(name = null)))
        assertEquals("Bar", PlaceMerge.merge(unnamed, "p2", true).knowledge.places.single().name)
    }

    @Test
    fun `several in a row end in one, and ids are followed to the end`() {
        val m = PlaceMerge.merge(Knowledge(places = listOf(at("p1", 0.0, visits = 5), at("p2", 60.0, visits = 3), at("p12", 90.0, visits = 9))))
        val left = m.knowledge.places.single()
        assertEquals(17, left.visits)
        assertEquals(setOf("p1", "p2", "p12") - left.id, m.renamed.keys)
        assertTrue(m.renamed.values.all { it == left.id })
        assertTrue(Geo.distanceM(left.lat, left.lon, at("x", 60.0).lat, -3.70) < 30, "at the middle of its visits")
    }

    @Test
    fun `keys kept in the settings follow`() {
        val gone = mapOf("p1" to "p7")
        assertEquals("faster:p7>p12:v1:v2", PlaceMerge.rename("faster:p1>p12:v1:v2", gone))
        assertEquals("p11>p7", PlaceMerge.rename("p11>p1", gone))
        assertEquals("p7", PlaceMerge.rename(SavedView("x", TripView(place = "p1", other = "p2")), gone).view.place)
    }

    @Test
    fun `places that are apart stay apart`() {
        val (inputs, _) = Simulator.generate(day, 28, Made.zone)
        val k = Simulator.run(inputs, Made.zone).first
        assertSame(k, PlaceMerge.merge(k).knowledge)
    }
}
