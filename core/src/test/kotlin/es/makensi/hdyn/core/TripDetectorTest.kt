package es.makensi.hdyn.core

import es.makensi.hdyn.core.detect.DetectorEvent
import es.makensi.hdyn.core.detect.DetectorState
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.detect.TripDetector
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TripDetectorTest {
    private val lat0 = 40.43
    private val lon0 = -3.70
    private fun north(m: Double) = lat0 + m / 111_320.0
    private fun fix(tMin: Double, m: Double, acc: Float = 10f) = Fix((tMin * 60_000).toLong(), north(m), lon0, acc)

    private fun feed(fixes: List<Fix>, s0: DetectorState = DetectorState()): Pair<DetectorState, List<DetectorEvent>> {
        var s = s0
        val ev = ArrayList<DetectorEvent>()
        for (f in fixes) { val st = TripDetector.onFix(s, f); s = st.state; ev += st.events }
        return s to ev
    }

    @Test
    fun `the departure is dated by the activity that said moving, not by the fix that noticed it`() {
        var (s, _) = feed(listOf(fix(0.0, 0.0), fix(30.0, 5.0)))
        s = TripDetector.onActivity(s, ActivityEvent(31 * 60_000L, Activity.WALKING))
        val (s2, ev) = feed(listOf(fix(35.0, 400.0)), s)
        assertEquals(Phase.MOVING, s2.phase)
        val started = ev.filterIsInstance<DetectorEvent.Started>().single()
        assertEquals(31 * 60_000L, started.start)
        assertEquals(60, started.uncertaintyS)
    }

    @Test
    fun `without a hint the departure is dated back by walking pace and its doubt is stated`() {
        val (_, ev) = feed(listOf(fix(0.0, 0.0), fix(20.0, 0.0), fix(40.0, 420.0)))
        val started = ev.filterIsInstance<DetectorEvent.Started>().single()
        // 420 m at 1.4 m/s = 5 min before the fix. It may have left any time after 20 min (last
        // seen) and up to 14 s before the fix (420 m at 30 m/s): ~20 min of doubt.
        assertEquals(35 * 60_000.0, started.start.toDouble(), 2_000.0)
        assertEquals(20 * 60.0 - 14, started.uncertaintyS.toDouble(), 3.0)
    }

    @Test
    fun `a motion hint survives a slow geofence but not a sit-down`() {
        var (s, _) = feed(listOf(fix(0.0, 0.0), fix(30.0, 5.0)))
        s = TripDetector.onActivity(s, ActivityEvent(31 * 60_000L, Activity.WALKING))
        s = TripDetector.onActivity(s, ActivityEvent(33 * 60_000L, Activity.IN_VEHICLE))
        // The departure is noticed 20 minutes later (the probe was skipped, the geofence was slow).
        val (_, ev) = feed(listOf(fix(51.0, 2000.0)), s)
        assertEquals(31 * 60_000L, ev.filterIsInstance<DetectorEvent.Started>().single().start, "the first motion dates it")

        var (h, _) = feed(listOf(fix(0.0, 0.0), fix(30.0, 5.0)))
        h = TripDetector.onActivity(h, ActivityEvent(31 * 60_000L, Activity.WALKING))
        h = TripDetector.onActivity(h, ActivityEvent(32 * 60_000L, Activity.STILL))
        assertEquals(null, h.motionHintAt, "pottering about and sitting down again is no departure")
    }

    @Test
    fun `a late-noticed walk is timed from its pace, a bus caught nearby keeps its doubt`() {
        val seen = 0L
        // Noticed 400 m out, then walking 1.3 m/s for 6 minutes.
        val walk = (0..24).map { Fix(30 * 60_000L + it * 15_000L, north(400.0 + it * 19.5), lon0, 8f) }
        val open = es.makensi.hdyn.core.detect.OpenTrip(25 * 60_000L, 30 * 60, lat0, lon0, seenAt = seen)
        val (refined, ok) = es.makensi.hdyn.core.detect.TripBuilder.refineStart(open, walk)
        assertTrue(ok)
        // 400 m at ~1.3 m/s ≈ 5 min before the first fix; doubt ≈ 35 % of that + 1 min.
        assertEquals((30 - 5.1) * 60_000.0, refined.start.toDouble(), 20_000.0)
        assertTrue(refined.startUncertaintyS in 120..200, "doubt ${refined.startUncertaintyS}")

        val bus = (0..24).map { Fix(30 * 60_000L + it * 15_000L, north(300.0 + it * 120.0), lon0, 8f) }
        assertEquals(false, es.makensi.hdyn.core.detect.TripBuilder.refineStart(open.copy(fromLat = lat0), bus).second)
    }

    @Test
    fun `the arrival is the first fix of the stay that ended the trip`() {
        val walk = (0..40).map { fix(1.0 + it * 0.25, it * 25.0) } // 1 km in 10 min
        val stay = (1..28).map { fix(11.0 + it * 0.25, 1000.0 + (it % 3) * 4.0) } // 7 min standing
        val (s, ev) = feed(listOf(fix(0.0, 0.0), fix(0.9, 0.0)) + walk + stay)
        val ended = ev.filterIsInstance<DetectorEvent.Ended>().single()
        assertEquals(Phase.STAYING, s.phase)
        assertTrue(ended.end in 10 * 60_000L..11 * 60_000L + 30_000, "end ${ended.end / 60_000.0}")
    }

    @Test
    fun `a walk that comes back where it began ends as a loop, not a stay halfway`() {
        val out = (0..12).map { fix(1.0 + it * 0.5, it * 30.0) }
        val back = (0..12).map { fix(8.0 + it * 0.5, 360.0 - it * 30.0) }
        val stay = (1..30).map { fix(15.0 + it * 0.25, 0.0) }
        val (_, ev) = feed(listOf(fix(0.0, 0.0)) + out + back + stay)
        val ended = ev.filterIsInstance<DetectorEvent.Ended>().single()
        assertTrue(ended.loop)
        assertTrue(ended.end >= 13 * 60_000L, "not cut at the turn: ${ended.end / 60_000.0}")
    }

    @Test
    fun `a vague fix never starts a trip`() {
        val (s, ev) = feed(listOf(fix(0.0, 0.0), fix(10.0, 300.0, acc = 400f), fix(20.0, 250.0, acc = 140f)))
        assertEquals(Phase.STAYING, s.phase)
        assertTrue(ev.none { it is DetectorEvent.Started })
    }

    @Test
    fun `fixes that stop coming end the trip at the last one`() {
        val walk = (0..20).map { fix(1.0 + it * 0.25, it * 30.0) }
        val (s, _) = feed(listOf(fix(0.0, 0.0), fix(0.9, 0.0)) + walk)
        val st = TripDetector.onTick(s, (6.0 * 60_000 + 31 * 60_000).toLong())
        val ended = st.events.filterIsInstance<DetectorEvent.Ended>().single()
        assertTrue(ended.timedOut)
        assertEquals(Phase.STAYING, st.state.phase)
    }

    @Test
    fun `a departure noticed late, far away, is dated with all its doubt`() {
        // Seen at home at 0 min; next fix 17 min later 2.4 km away (the phone was asleep).
        val (_, ev) = feed(listOf(fix(0.0, 0.0), fix(17.0, 2_400.0)))
        val started = ev.filterIsInstance<DetectorEvent.Started>().single()
        assertTrue(started.uncertaintyS > 15 * 60, "doubt ${started.uncertaintyS}s")
    }
}
