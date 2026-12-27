package es.makensi.hdyn.data

import java.io.File

/**
 * What accidents leave in the app's folder. Nobody else deletes it, so without this it would pile up for good:
 * half-written files of a process killed while saving, and copies set aside by a restore or an unreadable file.
 */
object Leftovers {
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    /** Time enough to notice that the wrong backup was restored. */
    const val BEFORE_RESTORE_DAYS = 30

    private val PART = Regex(""".+\.\d+-\d+\.part""")
    private fun isAside(f: File) = f.name.startsWith("knowledge.bad-") || f.name == "knowledge.before-restore" || f.name.endsWith(".unreadable")

    /** The copies set aside: what the user may delete. */
    fun aside(dir: File): List<File> = dir.listFiles { f -> f.isFile && isAside(f) }.orEmpty().toList()

    /** Daily. The latest unreadable knowledge stays: it may be all there is. Returns how many files went. */
    fun sweep(dir: File, now: Long): Int {
        val files = dir.listFiles { f -> f.isFile }.orEmpty()
        val old = files.filter { PART.matches(it.name) && now - it.lastModified() > HOUR } +
            files.filter { it.name.startsWith("knowledge.bad-") }.sortedByDescending { it.name }.drop(1) +
            files.filter { it.name == "knowledge.before-restore" && now - it.lastModified() > BEFORE_RESTORE_DAYS * DAY }
        return old.count { it.delete() }
    }
}
