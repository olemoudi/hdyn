package es.makensi.hdyn.data

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.store.KnowledgeCodec
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The one file of what HDYN has learnt (`knowledge.hdyn`, gzipped JSON). Every change goes
 * through [update]: serialised, written durably, then published. A file that cannot be read
 * is kept aside (`knowledge.bad-<time>`), never overwritten, and the app starts empty. Only bytes that do not decode
 * count: a read that fails is tried again and then thrown, with nothing touched (one bad read must not hide years).
 */
class KnowledgeRepo(private val dir: File) {
    private val file = File(dir, "knowledge.hdyn")
    private val mutex = Mutex()
    private val _flow = MutableStateFlow(Knowledge())
    val flow: StateFlow<Knowledge> = _flow
    @Volatile private var loaded = false

    val value: Knowledge get() = _flow.value

    suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock { loadLocked() }
    }

    private suspend fun loadLocked() {
        if (loaded) return
        val k = withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext Knowledge()
            val bytes = readPatiently(file)
            try { KnowledgeCodec.decode(bytes) } catch (it: Exception) {
                val aside = File(dir, "knowledge.bad-${System.currentTimeMillis()}")
                file.renameTo(aside)
                DiagLog.e("Knowledge", "unreadable knowledge kept aside as ${aside.name}", it)
                Knowledge()
            }
        }
        _flow.value = k
        loaded = true
        DiagLog.i("Knowledge", "loaded trips=${k.trips.size} places=${k.places.size}")
    }

    suspend fun update(f: (Knowledge) -> Knowledge): Knowledge = mutex.withLock {
        loadLocked()
        val before = _flow.value
        val next = withContext(Dispatchers.Default) { f(before) }
        if (next !== before && next != before) {
            withContext(Dispatchers.IO) { writeDurably(file) { it.write(KnowledgeCodec.encode(next)) } }
            _flow.value = next
        }
        next
    }

    /** Replaces everything (restore): the current file is kept as `knowledge.before-restore`. */
    suspend fun replace(f: (Knowledge) -> Knowledge) = mutex.withLock {
        loadLocked()
        val k = withContext(Dispatchers.Default) { f(_flow.value) }
        withContext(Dispatchers.IO) {
            if (file.exists()) file.copyTo(File(dir, "knowledge.before-restore"), overwrite = true)
            writeDurably(file) { it.write(KnowledgeCodec.encode(k)) }
        }
        _flow.value = k
        loaded = true
    }

    private val beforeRestore = File(dir, "knowledge.before-restore")
    val canUndoRestore: Boolean get() = beforeRestore.exists()

    /** Trips and places as they were before the last restore; what is here now takes their place aside, so it can be undone too. */
    suspend fun undoRestore() {
        val old = withContext(Dispatchers.IO) { KnowledgeCodec.decode(readPatiently(beforeRestore)) }
        replace { old }
    }

    /** Whether a file that could not be read is waiting aside. */
    fun hasUnreadable(): Boolean = dir.list().orEmpty().any { it.startsWith("knowledge.bad-") }

    fun sizeBytes(): Long = file.length()
}
