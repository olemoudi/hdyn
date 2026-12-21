package es.makensi.hdyn.core.steps

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/**
 * Everything the steps screen shows, from steps per day. "Days" are the days HDYN counted (from the first
 * reading on); averages never count days before that as zero. Today is shown but left out of averages and
 * records while it is not over.
 */
data class StepStats(
    val today: Long,
    val firstDay: LocalDate?,
    /** The last 30 days, oldest first, today last (0 for a day without data). */
    val last30: List<Pair<LocalDate, Long>>,
    val avg7: Long?,
    val avg30: Long?,
    val avg365: Long?,
    val avgAll: Long?,
    val thisWeek: Long,
    val thisMonth: Long,
    val thisYear: Long,
    val allTime: Long,
    /** Average per day of the week (Monday first), over the last year; null for a weekday never counted. */
    val byWeekday: Map<DayOfWeek, Long?>,
    val weekdaysAvg: Long?,
    val weekendAvg: Long?,
    /** The last 12 months, oldest first: total and daily average over the counted days of the month. */
    val months: List<Month>,
    val bestDay: Pair<LocalDate, Long>?,
    val bestWeek: Pair<LocalDate, Long>?,
    val bestMonth: Pair<YearMonth, Long>?,
    val days: Int,
) {
    data class Month(val month: YearMonth, val total: Long, val avgDay: Long?)

    companion object {
        fun of(perDay: Map<LocalDate, Long>, today: LocalDate): StepStats {
            val firstDay = perDay.keys.minOrNull()
            val complete = perDay.filterKeys { it < today }
            fun avgSince(days: Long): Long? = complete.filterKeys { it >= today.minusDays(days) }.values.takeIf { it.isNotEmpty() }?.average()?.toLong()
            fun sumFrom(from: LocalDate) = perDay.filterKeys { it >= from && it <= today }.values.sum()
            val year = complete.filterKeys { it >= today.minusDays(365) }
            val byWeekday = DayOfWeek.entries.associateWith { d -> year.filterKeys { it.dayOfWeek == d }.values.takeIf { it.isNotEmpty() }?.average()?.toLong() }
            val weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
            val thisMonth = YearMonth.from(today)
            val months = (11 downTo 0).map { back ->
                val m = thisMonth.minusMonths(back.toLong())
                val days = perDay.filterKeys { YearMonth.from(it) == m }
                val counted = days.filterKeys { it < today }
                Month(m, days.values.sum(), counted.values.takeIf { it.isNotEmpty() }?.average()?.toLong())
            }
            val weeks = complete.entries.groupBy { it.key.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }.mapValues { (_, e) -> e.sumOf { it.value } }
            val monthsAll = complete.entries.groupBy { YearMonth.from(it.key) }.mapValues { (_, e) -> e.sumOf { it.value } }
            return StepStats(
                today = perDay[today] ?: 0,
                firstDay = firstDay,
                last30 = (29 downTo 0).map { today.minusDays(it.toLong()) }.map { it to (perDay[it] ?: 0) },
                avg7 = avgSince(7), avg30 = avgSince(30), avg365 = avgSince(365),
                avgAll = complete.values.takeIf { it.isNotEmpty() }?.average()?.toLong(),
                thisWeek = sumFrom(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))),
                thisMonth = sumFrom(today.withDayOfMonth(1)),
                thisYear = sumFrom(today.withDayOfYear(1)),
                allTime = perDay.values.sum(),
                byWeekday = byWeekday,
                weekdaysAvg = year.filterKeys { it.dayOfWeek !in weekend }.values.takeIf { it.isNotEmpty() }?.average()?.toLong(),
                weekendAvg = year.filterKeys { it.dayOfWeek in weekend }.values.takeIf { it.isNotEmpty() }?.average()?.toLong(),
                months = months,
                bestDay = complete.maxByOrNull { it.value }?.toPair(),
                bestWeek = weeks.maxByOrNull { it.value }?.toPair(),
                bestMonth = monthsAll.maxByOrNull { it.value }?.toPair(),
                days = complete.size,
            )
        }
    }
}
