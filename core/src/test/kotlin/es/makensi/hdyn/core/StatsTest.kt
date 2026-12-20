package es.makensi.hdyn.core

import es.makensi.hdyn.core.analysis.Stats
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StatsTest {
    @Test
    fun `quartiles interpolate like R`() {
        val s = Stats.of(listOf(10, 20, 30, 40))!!
        assertEquals(25, s.medianS); assertEquals(17, s.p25S); assertEquals(32, s.p75S)
    }

    @Test
    fun `probability of being faster counts every pair and ties as half`() {
        assertEquals(1.0, Stats.probabilityFaster(listOf(1, 2), listOf(3, 4)))
        assertEquals(0.5, Stats.probabilityFaster(listOf(5), listOf(5)))
        assertEquals(0.75, Stats.probabilityFaster(listOf(1, 4), listOf(3, 5)))
    }
}
