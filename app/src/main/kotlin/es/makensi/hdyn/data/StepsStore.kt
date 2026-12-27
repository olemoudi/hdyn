package es.makensi.hdyn.data

import android.content.Context
import android.provider.Settings
import es.makensi.hdyn.core.steps.Steps
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.tracking.StepCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Steps per day (a few bytes a day, kept [KEEP_YEARS] years, backed up with the knowledge). Fed by [sample],
 * called where HDYN is awake anyway (watchdog, service, app shown): no wake-up of its own, no battery cost.
 */
class StepsStore(private val ctx: Context, private val file: File) {
    @Serializable
    private data class Saved(
        val days: Map<String, Long> = emptyMap(),
        val lastAt: Long = 0,
        val lastCounter: Long = -1,
        val lastBoot: Int = -1,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var saved = load()
    private val _flow = MutableStateFlow(toDays(saved))
    val flow: StateFlow<Map<LocalDate, Long>> = _flow

    private fun load(): Saved = runCatching { if (file.exists()) json.decodeFromString(Saved.serializer(), String(readPatiently(file))) else Saved() }
        .getOrElse { setAside(file); DiagLog.w("Steps", "unreadable steps kept aside: ${it.javaClass.simpleName}"); Saved() }

    private fun toDays(s: Saved) = s.days.mapNotNull { (d, n) -> runCatching { LocalDate.parse(d) to n }.getOrNull() }.toMap()

    private fun save(s: Saved) {
        writeTextDurably(file, json.encodeToString(Saved.serializer(), s))
        saved = s
        _flow.value = toDays(s)
    }

    fun lastReadingAt(): Long = saved.lastAt

    suspend fun sample(why: String) = mutex.withLock {
        val counter = StepCounter.read(ctx) ?: return@withLock
        val boot = runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1)
        val now = System.currentTimeMillis()
        val prev = saved.takeIf { it.lastCounter >= 0 }?.let { Steps.Reading(it.lastAt, it.lastCounter, it.lastBoot) }
        val next = Steps.Reading(now, counter, boot)
        val delta = Steps.delta(prev, next)
        val days = saved.days.toMutableMap()
        if (prev != null && delta > 0) {
            Steps.spread(prev.atMs, now, delta, ZoneId.systemDefault()).forEach { (d, n) -> days[d.toString()] = (days[d.toString()] ?: 0) + n }
        }
        val cutoff = LocalDate.now().minusYears(KEEP_YEARS).toString()
        // Not saved (a full disk): the next reading counts from the same one, so no step is lost.
        try { withContext(Dispatchers.IO) { save(Saved(days.filterKeys { it >= cutoff }, now, counter, boot)) } } catch (e: java.io.IOException) {
            DiagLog.w("Steps", "not saved: ${e.javaClass.simpleName}")
            return@withLock
        }
        if (prev == null) DiagLog.i("Steps", "first reading: counting from now ($why)")
        else if (next.bootCount != prev.bootCount) DiagLog.i("Steps", "reboot seen: +$delta since boot ($why)")
    }

    fun sizeBytes(): Long = file.length()

    /** All days, as the backup carries them. */
    fun forBackup(): Map<String, Long> = saved.days

    /** After a restore: the backup's days, keeping this phone's own count where both have one (the larger). */
    suspend fun restore(days: Map<String, Long>) = mutex.withLock {
        if (days.isEmpty()) return@withLock
        val merged = saved.days.toMutableMap()
        days.forEach { (d, n) -> merged[d] = maxOf(merged[d] ?: 0, n) }
        withContext(Dispatchers.IO) { save(saved.copy(days = merged)) }
    }

    companion object { const val KEEP_YEARS = 10L }
}
