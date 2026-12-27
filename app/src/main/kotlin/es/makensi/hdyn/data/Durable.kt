package es.makensi.hdyn.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * The phone's storage refusing writes (full): every file write reports here, and the app says it once in a while (a
 * full disk used to crash every settings tap; now nothing is saved and the user is told why).
 */
object StorageProblems {
    private val _fullAtMs = MutableStateFlow(0L)
    /** When a write last failed for lack of space (0 = never in this process). */
    val fullAtMs: StateFlow<Long> = _fullAtMs

    fun report(e: Throwable) {
        if (!isNoSpace(e)) return
        // Once a minute at most: every failed write would otherwise be a new value (a recomposition of the app's root).
        val now = System.currentTimeMillis()
        if (now - _fullAtMs.value >= 60_000) _fullAtMs.value = now
    }

    fun isNoSpace(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(6).any { t ->
        val m = t.message.orEmpty()
        m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)
    }
}

/**
 * Writes [f] whole or not at all: into "<name>.part", synced to the disk before it takes [f]'s name. Without the sync a
 * phone that loses power (or an emulator killed) can keep the new name with nothing in it — a file came back empty
 * that way (znhr). [write] must not close the stream.
 */
internal fun writeDurably(f: File, write: (OutputStream) -> Unit) {
    f.parentFile?.mkdirs()
    // Its own temporary file: two writers of one file (not under one lock) must not interleave into a shared ".part" and
    // rename garbage over it. Removed when anything fails (a full disk), so none is left behind.
    val tmp = File(f.parentFile, "${f.name}.${Thread.currentThread().id}-${System.nanoTime()}.part")
    try {
        FileOutputStream(tmp).use { out ->
            write(out)
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("could not replace ${f.name}")
        }
    } catch (e: Throwable) {
        tmp.delete()
        StorageProblems.report(e)
        throw e
    }
}

/** The bytes of [f]; a read that fails is tried twice more before it is thrown. */
internal fun readPatiently(f: File): ByteArray {
    repeat(2) {
        try { return f.readBytes() } catch (e: IOException) { Thread.sleep(200) }
    }
    return f.readBytes()
}

/** A file that cannot be read is worth keeping until someone looks: one per file, the latest. */
internal fun setAside(f: File) { if (f.exists()) f.renameTo(File(f.parentFile, "${f.name}.unreadable")) }

internal fun writeTextDurably(f: File, text: String) = writeDurably(f) { it.write(text.toByteArray(Charsets.UTF_8)) }
