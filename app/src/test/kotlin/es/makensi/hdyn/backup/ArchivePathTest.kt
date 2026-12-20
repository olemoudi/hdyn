package es.makensi.hdyn.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArchivePathTest {
    @Test
    fun `an archive sits next to the main file with its year`() {
        assertEquals("hdyn/knowledge-2025.hdyn", archivePath("hdyn/knowledge.hdyn", 2025))
        assertEquals("knowledge-2025.hdyn", archivePath("knowledge.hdyn", 2025))
        assertEquals("a/b/backup-2024", archivePath("a/b/backup", 2024))
    }
}
