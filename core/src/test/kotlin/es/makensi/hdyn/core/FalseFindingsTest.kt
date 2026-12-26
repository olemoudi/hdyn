package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random
import java.util.stream.IntStream
import kotlin.math.exp

/** A year of commuting, looked at after every trip as the app does: what is said must be there. */
class FalseFindingsTest {
    /** [effectS]: how much quicker the second way is; [rushS]: how much longer it takes from 8:10. */
    private fun commute(seed: Long, days: Int, spread: Double, effectS: Int = 0, rushS: Int = 0): List<Trip> {
        val r = Random(seed)
        return (0 until days).map { i ->
            val way = if (r.nextInt(10) < 3) 1 else 0
            val minute = 465 + r.nextDouble() * 45
            val s = 1800 * exp(r.nextGaussian() * spread) - way * effectS + if (minute >= 490) rushS else 0
            Made.trip("t$i", Made.workday(i), minute, s.toInt(), if (way == 1) Mode.TRANSIT else Mode.CAR, way)
        }
    }

    private fun insights(trips: List<Trip>): List<Insight> {
        val (a, b) = trips.partition { it.mode == Mode.CAR }
        return Insights.of(Knowledge(), listOf(Made.route(a, b)), Made.zone, now = trips.last().end)
    }

    private fun saidWithin(year: List<Trip>): Set<String> =
        (10..year.size).flatMapTo(HashSet()) { n -> insights(year.subList(0, n)).map { it.id.substringBefore(':') } }

    @Test
    fun `with nothing to find, hardly anything is found in a whole year`() {
        val n = 240
        // One spread is enough: evidence looks at the order of the trips, not at their minutes.
        val said = IntStream.range(0, n).parallel().mapToObj { saidWithin(commute(1000L + it, 220, 0.15)) }.toList()
        val kinds = said.flatten().groupingBy { it }.eachCount()
        val advice = said.count { "faster" in it || "departure" in it }
        println("false findings in a year: advice $advice, any ${said.count { it.isNotEmpty() }} of $n $kinds")
        assertTrue(advice <= n * 5 / 100, "advice: $kinds")
        assertTrue(said.count { it.isNotEmpty() } <= n * 10 / 100, "anything: $kinds")
    }

    @Test
    fun `a real difference is found in a few months`() {
        val way = (0 until 100).count { s -> insights(commute(s.toLong(), 60, 0.10, effectS = 360)).any { it is Insight.FasterVariant } }
        // Asked directly: whoever already leaves early gets no advice.
        val rush = (0 until 100).count { s ->
            val r = Made.route(commute(s.toLong(), 100, 0.10, rushS = 420).filter { it.mode == Mode.CAR })
            Insights.departure(r, r.variants.single(), Made.zone, r.lastTripAt)?.earlierIsFaster == true
        }
        println("found: way $way rush $rush of 100")
        assertTrue(way >= 80, "a way 6 min quicker in 60 trips: $way")
        assertTrue(rush >= 80, "7 min of rush hour in 100 days: $rush")
    }
}
