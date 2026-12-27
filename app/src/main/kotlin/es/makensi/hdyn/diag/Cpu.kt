package es.makensi.hdyn.diag

import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale

/**
 * The process's CPU time (from znhr): the log says what was spent while the app was open or closed, the report the total and
 * the busiest threads. It tells whether HDYN drains the battery other than by GPS, which [es.makensi.hdyn.tracking.BatteryLedger] cannot see.
 */
object Cpu {
    private var lastCpuMs = -1L
    private var lastAtMs = 0L

    /** "CPU +1.2 s in 58 min": since the last call (the first one: since the process started). */
    @Synchronized
    fun since(): String = runCatching {
        val cpu = Process.getElapsedCpuTime()
        val now = SystemClock.elapsedRealtime()
        val (fromCpu, fromAt) = if (lastCpuMs < 0) 0L to Process.getStartElapsedRealtime() else lastCpuMs to lastAtMs
        lastCpuMs = cpu
        lastAtMs = now
        "CPU +${secs(cpu - fromCpu)} in ${span(now - fromAt)}"
    }.getOrDefault("CPU ?")

    /** The process's CPU over its life and the live threads that used most (by name: a pool's threads together). */
    fun summary(): String = runCatching {
        val cpu = Process.getElapsedCpuTime()
        val age = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
        val share = if (age > 0) cpu * 100.0 / age else 0.0
        "CPU ${secs(cpu)} in ${span(age)} (${String.format(Locale.ROOT, "%.2f", share)} %)" +
            threads().takeIf { it.isNotEmpty() }?.let { t -> " · threads " + t.joinToString(", ") { (n, ms) -> "$n ${secs(ms)}" } }.orEmpty()
    }.getOrDefault("CPU ?")

    /** The busiest live threads, by name with its numbers dropped ("DefaultDispatch", "OkHttp …"), from /proc. */
    private fun threads(top: Int = 6): List<Pair<String, Long>> {
        val tick = Os.sysconf(OsConstants._SC_CLK_TCK).takeIf { it > 0 } ?: 100L
        val byName = HashMap<String, Long>()
        File("/proc/self/task").listFiles()?.forEach { dir ->
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@forEach
            val open = stat.indexOf('(')
            val close = stat.lastIndexOf(')')
            if (open < 0 || close < open) return@forEach
            val name = stat.substring(open + 1, close).replace(Regex("[0-9]+"), "#").trim()
            // After the name: state (field 3) … utime (14), stime (15).
            val f = stat.substring(close + 2).split(' ')
            val ticks = (f.getOrNull(11)?.toLongOrNull() ?: 0L) + (f.getOrNull(12)?.toLongOrNull() ?: 0L)
            byName[name] = (byName[name] ?: 0L) + ticks * 1000 / tick
        }
        return byName.entries.sortedByDescending { it.value }.take(top).filter { it.value > 0 }.map { it.key to it.value }
    }

    private fun secs(ms: Long): String = when {
        ms < 60_000 -> String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
        else -> "${ms / 60_000} min ${(ms % 60_000) / 1000} s"
    }

    private fun span(ms: Long): String = when {
        ms < 60_000 -> "${ms / 1000} s"
        ms < 3_600_000 -> "${ms / 60_000} min"
        ms < 48 * 3_600_000L -> "${ms / 3_600_000} h ${(ms % 3_600_000) / 60_000} min"
        else -> "${ms / 86_400_000} d ${(ms % 86_400_000) / 3_600_000} h"
    }
}
