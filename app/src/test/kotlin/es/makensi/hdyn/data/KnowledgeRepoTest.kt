package es.makensi.hdyn.data

import es.makensi.hdyn.core.model.Knowledge
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

class KnowledgeRepoTest {
    @TempDir lateinit var dir: File
    private fun named(n: String) = Knowledge(variantNames = mapOf("k" to n))
    private val file get() = File(dir, "knowledge.hdyn")

    @Test
    fun `a read that fails touches nothing`() = runBlocking {
        file.mkdirs() // reading a directory is an I/O error, not a damaged file
        val repo = KnowledgeRepo(dir)
        assertThrows<IOException> { runBlocking { repo.ensureLoaded() } }
        assertFalse(repo.hasUnreadable())
        file.delete()
        repo.ensureLoaded()
        assertEquals(Knowledge(), repo.value)
    }

    @Test
    fun `a damaged file is set aside and said`() = runBlocking {
        file.writeText("garbage")
        val repo = KnowledgeRepo(dir)
        repo.ensureLoaded()
        assertTrue(repo.hasUnreadable())
        assertEquals("garbage", dir.listFiles()!!.single().readText())
    }

    @Test
    fun `a restore can be undone, and the undoing too`() = runBlocking {
        val repo = KnowledgeRepo(dir)
        repo.update { named("mine") }
        assertFalse(repo.canUndoRestore)
        repo.replace { named("backup") }
        repo.undoRestore()
        assertEquals(named("mine"), repo.value)
        repo.undoRestore()
        assertEquals(named("backup"), KnowledgeRepo(dir).also { it.ensureLoaded() }.value)
    }
}
