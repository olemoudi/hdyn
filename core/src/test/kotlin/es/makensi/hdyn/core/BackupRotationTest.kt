package es.makensi.hdyn.core

import es.makensi.hdyn.core.store.BackupRotation
import es.makensi.hdyn.core.store.BackupRotation.Asset
import es.makensi.hdyn.core.store.BackupRotation.Slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit

class BackupRotationTest {
    private val start = LocalDate.of(2026, 12, 21)

    /** One backup a day for [days] days through the planner; returns what is left. */
    private fun run(days: Int, skip: Set<Int> = emptySet(), twicePerDay: Boolean = false): List<Asset> {
        var assets = emptyList<Asset>()
        var nextId = 1L
        for (d in 0 until days) {
            if (d in skip) continue
            repeat(if (twicePerDay) 2 else 1) {
                val up = Asset(nextId++, BackupRotation.uploadName(d * 1000L + it))
                assets = assets + up
                assets = BackupRotation.apply(assets, BackupRotation.plan(assets, up.id, start.plusDays(d.toLong())))
            }
        }
        return assets
    }

    @Test
    fun `never more than three, one per slot, today's always there`() {
        for (days in 1..120) {
            val left = run(days)
            val snaps = BackupRotation.snapshots(left)
            assertEquals(left.size, snaps.size, "only our names after $days days: $left")
            assertTrue(left.size <= 3)
            assertEquals(snaps.map { it.slot }.distinct(), snaps.map { it.slot })
            assertEquals(start.plusDays(days - 1L), snaps.first { it.slot == Slot.DAILY }.date)
        }
    }

    @Test
    fun `the weekly is 1 to 8 days old and the monthly about one to five weeks`() {
        for (days in 40..150) {
            val today = start.plusDays(days - 1L)
            val snaps = BackupRotation.snapshots(run(days)).associateBy { it.slot }
            val w = ChronoUnit.DAYS.between(snaps.getValue(Slot.WEEKLY).date, today)
            val m = ChronoUnit.DAYS.between(snaps.getValue(Slot.MONTHLY).date, today)
            assertTrue(w in 1..8, "weekly $w days old on day $days")
            assertTrue(m in 7..38, "monthly $m days old on day $days")
        }
    }

    @Test
    fun `a second backup the same day replaces today's only`() {
        val once = BackupRotation.snapshots(run(20)).map { it.slot to it.date }
        val twice = BackupRotation.snapshots(run(20, twicePerDay = true)).map { it.slot to it.date }
        assertEquals(once, twice)
    }

    @Test
    fun `days without a backup are fine`() {
        val snaps = BackupRotation.snapshots(run(60, skip = (10..25).toSet()))
        assertTrue(snaps.size <= 3 && snaps.any { it.slot == Slot.DAILY })
    }

    @Test
    fun `leftovers from a crash are cleaned up`() {
        val assets = listOf(
            Asset(1, "hdyn-daily-2026-12-20.hdyn"), Asset(2, "hdyn-daily-2026-12-19.hdyn"),
            Asset(3, "hdyn-upload-1.hdyn"), Asset(4, "hdyn-upload-2.hdyn"),
        )
        val left = BackupRotation.apply(assets, BackupRotation.plan(assets, 4, start))
        assertEquals(setOf("hdyn-daily-2026-12-21.hdyn", "hdyn-weekly-2026-12-20.hdyn"), left.map { it.name }.toSet())
    }
}
