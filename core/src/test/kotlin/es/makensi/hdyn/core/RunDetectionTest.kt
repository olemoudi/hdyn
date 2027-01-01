package es.makensi.hdyn.core

import es.makensi.hdyn.core.detect.DetectorState
import es.makensi.hdyn.core.detect.Engine
import es.makensi.hdyn.core.detect.MemoryJournal
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.detect.pathLengthM
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The run of 2027-01-01 that was thrown away: laps near home, a phone that is not sure to the metre, STILL said at every kerb. */
class RunDetectionTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val t0 = 1_798_831_800_000L
    private val lat0 = 40.43; private val lon0 = -3.70

    private fun at(tS: Int, x: Double, y: Double, acc: Float) =
        Fix(t0 + tS * 1000L, lat0 + y / 111_195.0, lon0 + x / 84_650.0, acc)

    /** Out 200 m, laps of a circle of radius [r], and home. Positions tremble as a receiver's do: slowly, within [acc]. */
    private fun run(everyS: Int, acc: Float, r: Double, mps: Double = 2.7, lengthM: Double = 5_000.0, seed: Long = 1): Pair<List<Fix>, Int> {
        val rnd = Random(seed)
        var nx = 0.0; var ny = 0.0
        val out = ArrayList<Fix>()
        val total = (lengthM / mps).toInt()
        fun put(t: Int, x: Double, y: Double) {
            nx = nx * 0.9 + rnd.nextGaussian() * acc * 0.28; ny = ny * 0.9 + rnd.nextGaussian() * acc * 0.28
            out += at(t, x + nx, y + ny, acc)
        }
        for (t in 0..total step everyS) {
            val m = t * mps
            val back = lengthM - m
            when {
                m < 200 -> put(t, 0.0, m)
                back < 200 -> put(t, 0.0, back)
                else -> { val a = (m - 200) / r; put(t, r * sin(a), 200 + r - r * cos(a)) }
            }
        }
        for (t in total + everyS..total + 480 step everyS) put(t, 0.0, 0.0)
        return out to total
    }

    private fun feed(fixes: List<Fix>, acts: List<ActivityEvent>): Pair<Knowledge, DetectorState> {
        val engine = Engine(MemoryJournal(), zone)
        var s = engine.onFix(DetectorState(), Knowledge(), at(-900, 0.0, 0.0, 15f)).state
        s = engine.onFix(s, Knowledge(), at(-30, 0.0, 0.0, 15f)).state
        var k = Knowledge()
        val all = fixes.map { it.t to it } + acts.map { it.t to it }
        for ((_, i) in all.sortedBy { it.first }) when (i) {
            is Fix -> { val o = engine.onFix(s, k, i); s = o.state; k = o.knowledge }
            is ActivityEvent -> s = engine.onActivity(s, i)
        }
        return k to s
    }

    private fun says(vararg e: Pair<Int, Activity>) = e.map { (t, a) -> ActivityEvent(t0 + t * 1000L, a) }

    @Test
    fun `laps near home are a run however unsure the positions`() {
        for (every in listOf(5, 10)) for (acc in listOf(5f, 12f, 18f, 25f)) for (r in listOf(75.0, 110.0, 250.0)) for (seed in 1L..3L) {
            val (fixes, total) = run(every, acc, r, seed = seed)
            val (k, s) = feed(fixes, says(20 to Activity.RUNNING, total + 20 to Activity.STILL))
            val what = "every=$every acc=$acc r=$r seed=$seed: ${k.trips.map { "${it.durationS}s ${it.distanceM}m ${it.mode} ${it.shape()}" }}"
            assertEquals(1, k.trips.size, what)
            val t = k.trips.single()
            assertEquals(Mode.RUN, t.mode, what)
            assertTrue(abs(t.durationS - total) < 180, what)
            assertEquals(Phase.STAYING, s.phase, what)
        }
    }

    @Test
    fun `standing for an hour is no distance`() {
        for (acc in listOf(5f, 12f, 25f, 45f)) for (seed in 1L..10L) {
            val rnd = Random(seed)
            var nx = 0.0; var ny = 0.0
            val still = (0..3600 step 10).map {
                nx = nx * 0.9 + rnd.nextGaussian() * acc * 0.28; ny = ny * 0.9 + rnd.nextGaussian() * acc * 0.28
                at(it, nx, ny, acc)
            }
            assertTrue(pathLengthM(still) < 500, "acc=$acc seed=$seed: ${pathLengthM(still)} m")
        }
    }

    @Test
    fun `a run is dated from its first stride, through kerbs and a check that still saw home`() {
        val (fixes, total) = run(10, 12f, 110.0)
        // As that night: at rest only a few checks; the one at 2:30 is still near the door, the next comes at 15 min.
        val seen = fixes.filter { (it.t - t0) / 1000 >= 900 }
        val near = at(150, 20.0, 60.0, 30f)
        val acts = says(0 to Activity.RUNNING, 270 to Activity.STILL, 272 to Activity.RUNNING, 330 to Activity.STILL, 359 to Activity.RUNNING,
            895 to Activity.STILL, 915 to Activity.RUNNING, total + 20 to Activity.STILL)
        val t = feed(listOf(near) + seen, acts).first.trips.single()
        assertTrue(abs(t.start - t0) < 60_000, "starts ${(t.start - t0) / 1000}s late")
        // A walk at home that stops and goes on is still dated from the last time it set off.
        val walk = says(0 to Activity.WALKING, 270 to Activity.STILL, 290 to Activity.WALKING)
        assertEquals(t0 + 290_000, feed(listOf(at(600, 0.0, 400.0, 10f)), walk).second.trip!!.start)
        // Nor does a run finished a while ago date a later walk.
        val later = says(0 to Activity.RUNNING, 100 to Activity.STILL, 400 to Activity.WALKING)
        assertEquals(t0 + 400_000, feed(listOf(at(700, 0.0, 400.0, 10f)), later).second.trip!!.start)
    }

    @Test
    fun `a trip thrown away says what was measured`() {
        val engine = Engine(MemoryJournal(), zone)
        var s = engine.onFix(DetectorState(), Knowledge(), at(0, 0.0, 0.0, 10f)).state
        val events = ArrayList<es.makensi.hdyn.core.detect.DetectorEvent>()
        for (f in listOf(at(60, 0.0, 180.0, 10f)) + (120..900 step 10).map { at(it, 0.0, 20.0, 10f) }) {
            val o = engine.onFix(s, Knowledge(), f); s = o.state; events += o.events
        }
        val c = events.filterIsInstance<es.makensi.hdyn.core.detect.DetectorEvent.Cancelled>().single()
        assertTrue(c.toString().contains("fixes="), "$c")
    }
}
