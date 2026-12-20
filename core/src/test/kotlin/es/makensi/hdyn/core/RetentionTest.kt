package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.store.KnowledgeCodec
import es.makensi.hdyn.core.store.Retention
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class RetentionTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val day = 86_400_000L
    private val k: Knowledge by lazy {
        val (inputs, _) = Simulator.generate(LocalDate.of(2026, 1, 5), 120, zone)
        Simulator.run(inputs, zone).first
    }
    private val end get() = k.trips.maxOf { it.end }
    private fun at(year: Int, month: Int) = LocalDate.of(year, month, 15).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test
    fun `recent trips are left alone and nothing is rewritten when nothing is due`() {
        val lastMonth = k.copy(trips = k.trips.filter { it.end > end - 30 * day })
        assertSame(lastMonth, Retention.compact(lastMonth, end + day, zone))
    }

    @Test
    fun `tracks thin with age, then go, and compacting twice changes nothing more`() {
        // The trips are from January–May 2026.
        val a = Retention.compact(k, at(2026, 9), zone)
        assertTrue(a.trips.all { it.detail == 1 })
        assertTrue(a.trips.sumOf { it.track.length } < k.trips.sumOf { it.track.length })
        assertSame(a, Retention.compact(a, at(2027, 12), zone), "last year: no change until New Year")
        val b = Retention.compact(a, at(2028, 1), zone)
        assertTrue(b.trips.all { it.detail == 2 })
        val c = Retention.compact(b, at(2030, 1), zone)
        assertTrue(c.trips.all { it.detail == Retention.TRACKLESS && it.track.isEmpty() })
        assertEquals(k.trips.map { it.durationS }, c.trips.map { it.durationS }, "every trip and its time is kept")
        assertSame(c, Retention.compact(c, at(2031, 6), zone))
    }

    @Test
    fun `thinned tracks still tell the same ways apart`() {
        fun shape(x: Knowledge) = Routes.of(x, zone).map { r -> r.key to r.variants.map { it.trips.size }.sorted() }
        assertEquals(shape(k), shape(Retention.compact(k, at(2026, 9), zone)))
        assertEquals(shape(k), shape(Retention.compact(k, at(2028, 1), zone)))
    }

    @Test
    fun `the file shrinks as it ages`() {
        val now = KnowledgeCodec.encode(k).size
        val aged = KnowledgeCodec.encode(Retention.compact(k, at(2028, 1), zone)).size
        val old = KnowledgeCodec.encode(Retention.compact(k, at(2030, 1), zone)).size
        assertTrue(aged < now && old < aged, "now=$now aged=$aged old=$old")
    }

    @Test
    fun `places seen once long ago are forgotten, anchors and repeated places never`() {
        val now = end + 200 * day
        val places = listOf(
            Place("p1", 40.0, -3.0, visits = 1, lastSeen = end), // once, 200 days ago
            Place("p2", 40.1, -3.0, visits = 1, lastSeen = now - day), // once, yesterday
            Place("p3", 40.2, -3.0, visits = 5, lastSeen = end - 900 * day), // repeated, long ago
            Place("p4", 40.3, -3.0, visits = 0, anchor = true, lastSeen = 0), // anchor
            Place("p5", 40.4, -3.0, visits = 1, ignored = true, lastSeen = 0), // "not a place": remembered
        )
        val trip = k.trips.first().copy(fromPlace = "p1", toPlace = "p3")
        val out = Retention.compact(Knowledge(places = places, trips = listOf(trip.copy(end = now - day, start = now - day - 600_000))), now, zone)
        assertEquals(listOf("p2", "p3", "p4", "p5"), out.places.map { it.id })
        assertEquals(null, out.trips.single().fromPlace)
        assertEquals("p3", out.trips.single().toPlace)
    }

    @Test
    fun `learnt places are capped`() {
        val now = end
        val many = (1..Retention.MAX_LEARNT_PLACES + 50).map { Place("p$it", 40.0 + it / 1000.0, -3.0, visits = 2 + it % 7, lastSeen = now - it * 1000L) }
        val out = Retention.compact(Knowledge(places = many), now, zone)
        assertEquals(Retention.MAX_LEARNT_PLACES, out.places.size)
    }
}
