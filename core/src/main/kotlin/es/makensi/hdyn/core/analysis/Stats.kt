package es.makensi.hdyn.core.analysis

import kotlin.math.floor

data class Stats(
    val n: Int,
    val medianS: Int,
    val p25S: Int,
    val p75S: Int,
    val minS: Int,
    val maxS: Int,
) {
    companion object {
        fun of(durations: List<Int>): Stats? {
            if (durations.isEmpty()) return null
            val s = durations.sorted()
            return Stats(s.size, quantile(s, 0.5), quantile(s, 0.25), quantile(s, 0.75), s.first(), s.last())
        }

        /** Linear interpolation between order statistics (type 7, R's default). */
        fun quantile(sorted: List<Int>, q: Double): Int {
            if (sorted.size == 1) return sorted[0]
            val h = (sorted.size - 1) * q
            val lo = floor(h).toInt()
            val hi = minOf(lo + 1, sorted.size - 1)
            return (sorted[lo] + (h - lo) * (sorted[hi] - sorted[lo])).toInt()
        }

        /**
         * How often a trip from [a] beats one from [b], over every pair (ties count half):
         * the common-language effect size. 0.8 = "a is faster 8 times out of 10".
         */
        fun probabilityFaster(a: List<Int>, b: List<Int>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.5
            var wins = 0.0
            for (x in a) for (y in b) wins += when {
                x < y -> 1.0
                x == y -> 0.5
                else -> 0.0
            }
            return wins / (a.size * b.size)
        }
    }
}
