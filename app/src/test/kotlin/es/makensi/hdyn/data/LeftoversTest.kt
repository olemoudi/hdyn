package es.makensi.hdyn.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LeftoversTest {
    @TempDir lateinit var dir: File
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private fun file(name: String, ageMs: Long) = File(dir, name).apply { writeText("x"); setLastModified(now - ageMs) }

    @Test
    fun `leftovers go and what matters stays`() {
        file("knowledge.hdyn", 400 * day)
        file("steps.json", 400 * day)
        file("knowledge.hdyn.12-3456.part", 2 * day) // a process killed while saving
        file("steps.json.7-99.part", 1_000) // being written now
        file("knowledge.bad-1700000000000", 300 * day)
        file("knowledge.bad-1750000000000", 200 * day)
        file("knowledge.before-restore", 31 * day)
        file("settings.json.unreadable", 90 * day)
        assertEquals(3, Leftovers.sweep(dir, now))
        assertEquals(
            setOf("knowledge.hdyn", "steps.json", "steps.json.7-99.part", "knowledge.bad-1750000000000", "settings.json.unreadable"),
            dir.list()!!.toSet(),
        )
        assertEquals(setOf("knowledge.bad-1750000000000", "settings.json.unreadable"), Leftovers.aside(dir).map { it.name }.toSet())
        assertEquals(0, Leftovers.sweep(dir, now))
    }

    @Test
    fun `a restore can be regretted for a month`() {
        file("knowledge.before-restore", 29 * day)
        assertEquals(0, Leftovers.sweep(dir, now))
    }

    @Test
    fun `an unreadable file is set aside, not written over`() {
        val f = file("steps.json", 0)
        setAside(f); f.writeText("new")
        assertEquals("x", File(dir, "steps.json.unreadable").readText())
    }
}
