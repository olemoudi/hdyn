package es.makensi.hdyn.tracking

import es.makensi.hdyn.core.detect.Journal
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.diag.DiagLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The trip in progress, one JSON line per fix or activity, appended (never rewritten) so a
 * process death mid-trip loses at most the line being written. Deleted when the trip ends:
 * raw positions never outlive their trip.
 */
class FileJournal(private val file: File) : Journal {
    @Serializable
    private data class Line(val f: Fix? = null, val a: ActivityEvent? = null)

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Synchronized override fun append(f: Fix) = write(Line(f = f))
    @Synchronized override fun append(a: ActivityEvent) = write(Line(a = a))

    private fun write(l: Line) {
        runCatching { file.appendText(json.encodeToString(Line.serializer(), l) + "\n") }
            .onFailure { DiagLog.w("Journal", "append failed: ${it.javaClass.simpleName}") }
    }

    private fun lines(): List<Line> = runCatching {
        if (!file.exists()) emptyList()
        else file.readLines().mapNotNull { l -> runCatching { json.decodeFromString(Line.serializer(), l) }.getOrNull() }
    }.getOrDefault(emptyList())

    @Synchronized override fun fixes(): List<Fix> = lines().mapNotNull { it.f }
    @Synchronized override fun activities(): List<ActivityEvent> = lines().mapNotNull { it.a }
    @Synchronized override fun clear() { file.delete() }

    fun sizeBytes(): Long = file.length()
}
