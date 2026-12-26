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
            val sorted = b.toIntArray().also { it.sort() }
            /** How many of [b] are below [v]. */
            fun below(v: Int): Int {
                var lo = 0; var hi = sorted.size
                while (lo < hi) { val mid = (lo + hi) / 2; if (sorted[mid] < v) lo = mid + 1 else hi = mid }
                return lo
            }
            var wins = 0.0
            for (x in a) { val upTo = below(x + 1); wins += (sorted.size - upTo) + (upTo - below(x)) * 0.5 }
            return wins / (a.size.toDouble() * b.size)
        }

        /**
         * How sure it is that trips from the first of each pair are quicker than those from the second, in standard
         * errors (Mann-Whitney over groups, van Elteren's weights). Positive = the first is quicker. Unlike
         * [probabilityFaster], it grows with the number of trips: three lucky ones prove nothing.
         */
        fun evidence(groups: List<Pair<List<Int>, List<Int>>>): Double {
            var sum = 0.0
            var variance = 0.0
            for ((a, b) in groups) {
                if (a.isEmpty() || b.isEmpty()) continue
                val pairs = a.size.toDouble() * b.size
                val w = 1.0 / (a.size + b.size + 1)
                sum += w * pairs * (probabilityFaster(a, b) - 0.5)
                variance += w * pairs / 12
            }
            return if (variance == 0.0) 0.0 else sum / kotlin.math.sqrt(variance)
        }

        fun evidence(a: List<Int>, b: List<Int>): Double = evidence(listOf(a to b))
    }
}
