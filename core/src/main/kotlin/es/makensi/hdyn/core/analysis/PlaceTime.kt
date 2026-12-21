package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Time spent at one place: a stay between arriving (a trip's end) and leaving (the next trip's start). */
data class Stay(val placeId: String, val start: Long, val end: Long) {
    val durationS: Long get() = (end - start) / 1000
}

/** Where the time goes, for one place. Weeks start on Monday, in the phone's zone. */
data class PlaceStats(
    val placeId: String,
    /** The last [PlaceTime.WEEKS] weeks, oldest first; the last one is this week so far. */
    val weeksS: List<Long>,
    /** Mean of the complete weeks since the place was first stayed at; null before one complete week. */
    val averageWeekS: Long?,
    val last4WeeksS: Long,
    val visitsLast4Weeks: Int,
    /** Usual minute of the day of arriving and leaving (median of the stays of the last weeks); null with few. */
    val arriveMinute: Int?,
    val leaveMinute: Int?,
    val lastStayEnd: Long?,
) {
    val thisWeekS: Long get() = weeksS.last()
}

/**
 * Stays are not stored: they are rebuilt from the trips (arrive at A, next trip leaves from A), so this costs
 * no file space and no battery. A stay that is going on now is counted up to [now] when the caller says where
 * the phone is ([currentPlace]). Gaps longer than [MAX_STAY_MS] are not trusted (the phone was off, tracking
 * paused) and are left out.
 */
object PlaceTime {
    const val WEEKS = 9
    const val MAX_STAY_MS = 14 * 86_400_000L
    private const val MIN_TYPICAL_STAY_S = 30 * 60

    fun stays(k: Knowledge, now: Long, currentPlace: String? = null, since: Long = 0): List<Stay> {
        val trips = k.trips.filter { it.end >= since || it.start >= since }.sortedBy { it.start }
        val out = ArrayList<Stay>()
        for (i in trips.indices) {
            val arrived = trips[i]
            val at = arrived.toPlace ?: continue
            val next = trips.getOrNull(i + 1)
            val end = when {
                next != null -> if (next.fromPlace == at) next.start else continue
                currentPlace == at -> now
                else -> continue
            }
            if (end > arrived.end && end - arrived.end <= MAX_STAY_MS) out += Stay(at, arrived.end, end)
        }
        return out
    }

    fun stats(k: Knowledge, zone: ZoneId, now: Long, currentPlace: String? = null): Map<String, PlaceStats> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val weekStarts = (WEEKS - 1 downTo 0).map { monday.minusWeeks(it.toLong()).atStartOfDay(zone).toInstant().toEpochMilli() }
        val from = weekStarts.first()
        val fourWeeksAgo = now - 28 * 86_400_000L
        val all = stays(k, now, currentPlace)
        val firstStay = all.groupBy { it.placeId }.mapValues { (_, s) -> s.minOf { it.start } }
        return all.filter { it.end > from }.groupBy { it.placeId }.mapValues { (id, stays) ->
            val weeks = LongArray(WEEKS)
            for (s in stays) {
                for (w in 0 until WEEKS) {
                    val ws = weekStarts[w]
                    val we = if (w + 1 < WEEKS) weekStarts[w + 1] else Long.MAX_VALUE
                    val overlap = minOf(s.end, we, now) - maxOf(s.start, ws)
                    if (overlap > 0) weeks[w] += overlap / 1000
                }
            }
            val firstWeek = weekStarts.indexOfLast { it <= (firstStay[id] ?: from) }.coerceAtLeast(0)
            // Complete weeks only, and only from the first week fully after the place appeared.
            val complete = (firstWeek + 1 until WEEKS - 1).map { weeks[it] }
            val recent = stays.filter { it.end > fourWeeksAgo }
            val typical = stays.filter { it.durationS >= MIN_TYPICAL_STAY_S && it.end <= now }
            PlaceStats(
                placeId = id,
                weeksS = weeks.toList(),
                averageWeekS = complete.takeIf { it.isNotEmpty() }?.average()?.toLong(),
                last4WeeksS = recent.sumOf { minOf(it.end, now) - maxOf(it.start, fourWeeksAgo) } / 1000,
                visitsLast4Weeks = recent.count { it.start >= fourWeeksAgo },
                arriveMinute = typical.takeIf { it.size >= 3 }?.let { median(it.map { s -> minuteOfDay(s.start, zone) }) },
                leaveMinute = typical.takeIf { it.size >= 3 }?.let { median(it.map { s -> minuteOfDay(s.end, zone) }) },
                lastStayEnd = stays.maxOfOrNull { it.end },
            )
        }
    }

    /** Hours a week at each place this week (top ones), for "where your time went". */
    fun thisWeek(stats: Map<String, PlaceStats>): List<Pair<String, Long>> =
        stats.values.filter { it.thisWeekS > 0 }.sortedByDescending { it.thisWeekS }.map { it.placeId to it.thisWeekS }

    private fun median(xs: List<Int>): Int = xs.sorted()[xs.size / 2]
    private fun minuteOfDay(t: Long, zone: ZoneId) = Instant.ofEpochMilli(t).atZone(zone).let { it.hour * 60 + it.minute }

}
