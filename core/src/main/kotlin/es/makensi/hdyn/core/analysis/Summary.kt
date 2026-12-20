package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Mode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Time on the move in one week, by mode. */
data class WeekTotals(
    val monday: LocalDate,
    val trips: Int,
    val movingS: Long,
    val distanceM: Long,
    val byMode: Map<Mode, Long>,
)

data class Summary(
    val thisWeek: WeekTotals,
    /** The previous weeks, oldest first, for the trend line and the average. */
    val previous: List<WeekTotals>,
) {
    /** Average of the previous weeks that had any trip, or null with none. */
    val averageMovingS: Long? get() = previous.filter { it.trips > 0 }.takeIf { it.isNotEmpty() }?.map { it.movingS }?.average()?.toLong()
}

object Summaries {
    fun weekly(k: Knowledge, zone: ZoneId, now: Long, weeksBack: Int = 8): Summary {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        fun week(m: LocalDate): WeekTotals {
            val from = m.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = m.plusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val trips = k.trips.filter { it.start in from until to && !it.excluded }
            val byMode = trips.groupBy { it.effectiveMode }.mapValues { (_, l) -> l.sumOf { it.durationS.toLong() } }
            return WeekTotals(m, trips.size, trips.sumOf { it.durationS.toLong() }, trips.sumOf { it.distanceM.toLong() }, byMode)
        }
        return Summary(week(monday), (weeksBack downTo 1).map { week(monday.minusWeeks(it.toLong())) })
    }
}
