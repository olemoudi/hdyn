package es.makensi.hdyn.core

import es.makensi.hdyn.core.activity.Runs
import es.makensi.hdyn.core.detect.DetectorState
import es.makensi.hdyn.core.detect.Engine
import es.makensi.hdyn.core.detect.MemoryJournal
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.store.KnowledgeCodec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.util.Random
import kotlin.math.abs

/** Lights, a drink, a shoelace: one run, and a pace of the time spent running. */
class RunPausesTest {
    private val zone = ZoneId.of("Europe/Madrid")
    private val t0 = 1_798_831_800_000L
    private val home = Place("p1", 40.43, -3.70, name = "h", anchor = true)

    /**
     * From the door, in stretches of (seconds, m/s), north and back south from half way; 0 m/s is a halt, which the phone
     * calls STILL after 8 s, then WALKING and RUNNING again late, as the real one does.
     */
    private fun go(vararg parts: Pair<Int, Double>, every: Int = 10, acc: Float = 8f, seed: Long = 1, places: List<Place> = listOf(home)): Knowledge {
        val rnd = Random(seed)
        val engine = Engine(MemoryJournal(), zone)
        var k = Knowledge(places = places, nextPlaceNumber = 9)
        var s = DetectorState()
        val total = parts.sumOf { it.first * it.second }
        val inputs = ArrayList<Pair<Long, Any>>()
        var nx = 0.0; var ny = 0.0
        fun fix(t: Int, m: Double) {
            nx = nx * 0.9 + rnd.nextGaussian() * acc * 0.28; ny = ny * 0.9 + rnd.nextGaussian() * acc * 0.28
            val y = minOf(m, total - m)
            inputs += (t0 + t * 1000L).let { it to Fix(it, 40.43 + (y + ny) / 111_195.0, -3.70 + nx / 84_650.0, acc) }
        }
        fun say(t: Int, a: Activity) { inputs += (t0 + t * 1000L).let { it to ActivityEvent(it, a) } }
        fix(-900, 0.0); fix(-20, 0.0); say(5, Activity.RUNNING)
        var t = 0; var m = 0.0
        for ((i, p) in parts.withIndex()) {
            val (dur, v) = p
            if (v == 0.0) { say(t + 8, Activity.STILL); say(t + dur + 12, Activity.WALKING); say(t + dur + 30, Activity.RUNNING) }
            else if (v < 2) say(t + 15, Activity.WALKING)
            else if (i > 0 && parts[i - 1].second in 0.1..2.0) say(t + 15, Activity.RUNNING)
            for (x in 1..dur) { t++; m += v; if (t % every == 0) fix(t, m) }
        }
        say(t + 20, Activity.STILL)
        for (x in t + every..t + 600 step every) fix(x - x % every, total)
        for ((_, i) in inputs.sortedBy { it.first }) when (i) {
            is Fix -> { val o = engine.onFix(s, k, i); s = o.state; k = o.knowledge }
            is ActivityEvent -> s = engine.onActivity(s, i)
        }
        return k
    }

    private fun Knowledge.what() = trips.joinToString { "${it.mode} ${it.durationS}s ${it.distanceM}m ${it.shape()} ${it.run}" }

    @Test
    fun `lights stay in the run and out of its pace`() {
        // 5.4 km at 2.7 m/s (370 s a km) with a light every 675 m.
        for (halt in listOf(25, 45, 90)) for ((every, acc) in listOf(5 to 6f, 10 to 8f, 10 to 15f)) for (seed in 1L..4L) {
            val parts = (1..8).flatMap { listOf(250 to 2.7, halt to 0.0) }.dropLast(1)
            val k = go(*parts.toTypedArray(), every = every, acc = acc, seed = seed)
            val what = "halt=$halt every=$every acc=$acc seed=$seed: ${k.what()}"
            val run = Runs.of(k.trips.single())!!
            assertEquals(Mode.RUN, run.trip.mode, what)
            assertTrue(abs(run.info.distanceM - 5400) < 220, what)
            assertTrue(abs(run.paceS - 370) < 20, "pace ${run.paceS} $what")
            assertTrue(abs(run.info.pausedS - 7 * halt) < 7 * 12, what)
            assertEquals(5, run.info.splits.size, what)
            assertTrue(run.info.splits.all { abs(it - 370) < 45 }, what)
            // A fastest time is by the clock on the wall.
            assertTrue(run.info.best.getValue(5000) >= 5000 / 2.7 + 6 * halt - 90, what)
        }
    }

    @Test
    fun `a run without halts has none`() {
        for ((every, acc) in listOf(5 to 6f, 10 to 8f, 10 to 15f, 10 to 25f)) for (v in listOf(2.1, 2.7, 3.5)) for (seed in 1L..4L) {
            val k = go(1800 to v, every = every, acc = acc, seed = seed)
            val run = Runs.of(k.trips.single())!!
            assertTrue(run.info.pausedS <= 15, "every=$every acc=$acc v=$v: ${k.what()}")
        }
    }

    @Test
    fun `walking to catch breath is moving, not a halt`() {
        val run = Runs.of(go(700 to 2.8, 120 to 1.3, 500 to 2.8).trips.single())!!
        assertEquals(Mode.RUN, run.trip.mode)
        assertTrue(run.info.pausedS <= 10, "${run.info}")
    }

    @Test
    fun `short runs with walks between are one run, two dashes are not`() {
        val k = go(200 to 2.8, 200 to 1.3, 200 to 2.8, 200 to 1.3, 200 to 2.8, 200 to 1.3, 200 to 2.8)
        assertEquals(Mode.RUN, k.trips.single().mode, k.what())
        val dashes = go(400 to 1.35, 90 to 3.0, 800 to 1.35, 90 to 3.0, 400 to 1.35)
        assertEquals(Mode.WALK, dashes.trips.single().mode, dashes.what())
    }

    @Test
    fun `a rest by a known place neither ends the run nor splits it`() {
        // Turning at the half way point, where a friend lives.
        val friend = Place("p2", 40.43 + 700 * 2.7 / 111_195.0, -3.70, name = "f", anchor = true, visits = 5)
        for (rest in listOf(120, 240, 420, 600)) {
            val k = go(700 to 2.7, rest to 0.0, 700 to 2.7, places = listOf(home, friend))
            val run = Runs.of(k.trips.single())!!
            assertEquals(Mode.RUN, run.trip.mode, k.what())
            assertEquals("p1", run.trip.toPlace)
            assertTrue(abs(run.paceS - 370) < 25, "rest=$rest pace ${run.paceS} ${k.what()}")
            assertTrue(abs(run.info.pausedS - rest) < 45, "rest=$rest ${k.what()}")
            assertTrue(run.trip.stops.none { it.visit }, "no errand")
        }
    }

    @Test
    fun `the halts survive being saved`() {
        val k = go(600 to 2.7, 60 to 0.0, 600 to 2.7)
        assertTrue(k.trips.single().run!!.pausedS > 40)
        assertEquals(k.trips.single().run, KnowledgeCodec.decode(KnowledgeCodec.encode(k)).trips.single().run)
    }
}
