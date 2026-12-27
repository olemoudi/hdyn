package es.makensi.hdyn.core

import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.detect.*
import es.makensi.hdyn.core.model.Changelog
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

/** Processes die, disks fill up and clocks jump: no trip lost, none doubled, never blind. */
class ReliabilityTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val min = 60_000L
    private val t0 = 1_772_000_000_000L
    private fun fix(m: Long, metres: Double) = Fix(t0 + m * min, 40.4 + metres / 111_195.0, -3.7, 10f, null)

    /** 10 min at home, 20 min walking 100 m a minute, then still. */
    private val outing = (0L..10).map { fix(it, 0.0) } + (11L..30).map { fix(it, (it - 10) * 100.0) } + (31L..45).map { fix(it, 2000.0) }

    @Test
    fun `a trip that could not be saved is there at the next fix`() {
        val engine = Engine(MemoryJournal(), zone)
        var s = DetectorState(); var k = Knowledge(); var failures = 0
        for (f in outing) {
            val out = engine.onFix(s, k, f)
            // The disk is full the first two times: the app keeps the state it had, journal included.
            if (out.trip != null && failures < 2) { failures++; continue }
            s = out.state; k = out.knowledge
        }
        assertEquals(2, failures)
        val t = k.trips.single()
        assertEquals(20.0, t.durationS / 60.0, 3.0)
        assertTrue(t.distanceM in 1_700..2_200, "with its track: ${t.distanceM} m")
    }

    @Test
    fun `a trip that ends twice is kept once`() {
        val engine = Engine(MemoryJournal(), zone)
        var s = DetectorState(); var k = Knowledge()
        for (f in outing) {
            val out = engine.onFix(s, k, f)
            k = out.knowledge
            if (out.trip != null) { // died before the state was saved: the next fix ends it again
                val again = engine.onFix(s, k, f.copy(t = f.t + 10_000))
                assertSame(k, again.knowledge)
                s = again.state
            } else s = out.state
        }
        assertEquals(1, k.trips.size)
        assertEquals(1, k.places.last().visits)
    }

    @Test
    fun `months of trips come out the same with the duplicate check`() {
        val (inputs, _) = Simulator.generate(LocalDate.of(2026, 3, 2), 14, zone)
        val k = Simulator.run(inputs, zone).first
        for (t in k.trips) assertSame(k, KnowledgeOps.addTrip(k, t, zone))
    }

    @Test
    fun `a clock put back does not leave the detector blind`() {
        val engine = Engine(MemoryJournal(), zone)
        var s = DetectorState()
        s = engine.onFix(s, Knowledge(), fix(0, 0.0)).state
        s = engine.onFix(s, Knowledge(), fix(3 * 24 * 60, 0.0)).state // the clock three days ahead for a while
        val now = t0 + 10 * min
        assertEquals(Phase.STAYING, engine.onFix(s, Knowledge(), fix(10, 900.0)).state.phase, "taken for a stale fix")
        val healed = TripDetector.clockPutBack(s, now)
        assertEquals(Phase.MOVING, engine.onFix(healed, Knowledge(), fix(10, 900.0)).state.phase)
        assertTrue(healed.stay!!.lastSeen <= now)
        assertSame(healed, TripDetector.clockPutBack(healed, now), "nothing to do with a good clock")
    }

    @Test
    fun `release notes read newest first and never of the future`() {
        val json = """{"0.1.9-alpha":{"es":"nueve","en":"nine"},"0.1.15-alpha":{"es":"quince"},"0.1.16-alpha":{"es":"x"},"0.1.10-alpha":{"en":"ten"},"bad":3}"""
        val l = Changelog.parse(json, "0.1.15-alpha")
        assertEquals(listOf("0.1.15-alpha", "0.1.10-alpha", "0.1.9-alpha"), l.map { it.version })
        assertEquals("ten", l[1].text("es"))
        assertNotNull(Changelog.parse("not json", "1"))
    }
}
