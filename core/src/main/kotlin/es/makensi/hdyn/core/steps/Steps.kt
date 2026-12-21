package es.makensi.hdyn.core.steps

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Daily steps from the phone's hardware step counter, read only when HDYN is awake anyway. The counter counts
 * from boot in a low-power chip, so reading it now and then loses nothing; the steps between two readings are
 * spread over that time ([spread]), which matters only across midnight (usually asleep).
 */
object Steps {
    /** One reading of the counter. [bootCount] tells a reboot (the counter restarts at 0) from a quiet day. */
    data class Reading(val atMs: Long, val counter: Long, val bootCount: Int)

    /** Steps between two readings: after a reboot (or a counter that went back), everything counted since boot. */
    fun delta(prev: Reading?, next: Reading): Long = when {
        prev == null -> 0 // the first reading is the baseline: steps before it are not ours to date
        next.atMs <= prev.atMs -> 0
        next.bootCount != prev.bootCount || next.counter < prev.counter -> next.counter
        else -> next.counter - prev.counter
    }

    /** [steps] taken between [fromMs] and [toMs], spread evenly over that time, by local day. */
    fun spread(fromMs: Long, toMs: Long, steps: Long, zone: ZoneId): Map<LocalDate, Long> {
        if (steps <= 0 || toMs <= fromMs) return emptyMap()
        val out = LinkedHashMap<LocalDate, Long>()
        var day = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate()
        var given = 0L
        val total = (toMs - fromMs).toDouble()
        while (true) {
            val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val segEnd = minOf(dayEnd, toMs)
            val segStart = maxOf(day.atStartOfDay(zone).toInstant().toEpochMilli(), fromMs)
            val last = segEnd >= toMs
            val share = if (last) steps - given else Math.round(steps * (segEnd - segStart) / total)
            if (share > 0) out[day] = share
            given += share
            if (last) break
            day = day.plusDays(1)
        }
        return out
    }
}
