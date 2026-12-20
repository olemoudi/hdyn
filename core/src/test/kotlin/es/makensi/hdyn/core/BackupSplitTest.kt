package es.makensi.hdyn.core

import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.store.BackupSplit
import es.makensi.hdyn.core.store.KnowledgeCodec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class BackupSplitTest {
    private val zone = ZoneId.of("Europe/Madrid")

    @Test
    fun `closed years go to archives and join gives back the same knowledge`() {
        val (inputs, _) = Simulator.generate(LocalDate.of(2025, 11, 3), 90, zone)
        val k = Simulator.run(inputs, zone).first
        val now = LocalDate.of(2026, 2, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val parts = BackupSplit.split(k, now, zone)
        assertEquals(setOf(2025), parts.archives.keys)
        assertTrue(parts.main.trips.isNotEmpty() && parts.archives.getValue(2025).trips.isNotEmpty())
        assertTrue(parts.archives.getValue(2025).places.isEmpty(), "places live in the main piece only")
        assertEquals(k, BackupSplit.join(parts.main, parts.archives.values))
        assertTrue(KnowledgeCodec.encode(parts.main).size < KnowledgeCodec.encode(k).size)
    }

    @Test
    fun `nothing to archive in the first year`() {
        val (inputs, _) = Simulator.generate(LocalDate.of(2026, 1, 5), 20, zone)
        val k = Simulator.run(inputs, zone).first
        val parts = BackupSplit.split(k, LocalDate.of(2026, 3, 1).atStartOfDay(zone).toInstant().toEpochMilli(), zone)
        assertTrue(parts.archives.isEmpty())
        assertEquals(k, parts.main)
    }
}
