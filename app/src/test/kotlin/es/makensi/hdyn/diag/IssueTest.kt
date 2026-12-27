package es.makensi.hdyn.diag

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class IssueTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private fun first(s: Issue.Signals, hidden: Set<String> = emptySet()) = Issue.first(s, hidden, now)

    @Test
    fun `one at a time, the worst first, none when all is well`() {
        assertNull(first(Issue.Signals()))
        val all = Issue.Signals(unreadable = true, storageFull = true, restricted = true, unusedRestrictions = true, gap = true)
        assertEquals(Issue.UNREADABLE, first(all))
        assertEquals(Issue.UNUSED, first(all.copy(unreadable = false, storageFull = false, restricted = false)))
        assertEquals(Issue.GAP, first(all.copy(unreadable = false, storageFull = false, restricted = false), setOf("UNUSED")))
    }

    @Test
    fun `a backup is news after days of failing, not after one bad night`() {
        val s = Issue.Signals(backupOn = true, backupError = "NETWORK", lastBackupAt = now - day)
        assertNull(first(s))
        assertEquals(Issue.BACKUP, first(s.copy(lastBackupAt = now - 4 * day)))
        assertNull(first(s.copy(lastBackupAt = now - 4 * day, backupError = null)), "nothing changed to back up")
        assertNull(first(s.copy(lastBackupAt = now - 4 * day, backupOn = false)))
    }

    @Test
    fun `a paused HDYN misses nothing`() {
        assertNull(first(Issue.Signals(restricted = true, unusedRestrictions = true, gap = true, paused = true)))
    }
}
