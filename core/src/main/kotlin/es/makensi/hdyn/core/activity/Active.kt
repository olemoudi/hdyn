package es.makensi.hdyn.core.activity

import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/** What the body did in one day. */
data class ActiveDay(
    val steps: Long = 0,
    /** On foot, metres: the runs as measured, and the rest from the steps or from the trips, whichever saw more. */
    val footM: Int = 0,
    val runM: Int = 0,
    val bikeM: Int = 0,
    /** Walking, running and cycling in trips. */
    val activeS: Int = 0,
)

enum class ActiveMeasure { STEPS, FOOT, RUN, BIKE, TIME }

enum class Span { WEEK, MONTH, YEAR }

/** A week (from Monday), a month or a year. */
data class Period(val span: Span, val from: LocalDate) {
    /** The first day after it. */
    val until: LocalDate get() = when (span) { Span.WEEK -> from.plusWeeks(1); Span.MONTH -> from.plusMonths(1); Span.YEAR -> from.plusYears(1) }

    fun move(by: Long) = Period(span, when (span) { Span.WEEK -> from.plusWeeks(by); Span.MONTH -> from.plusMonths(by); Span.YEAR -> from.plusYears(by) })

    operator fun contains(d: LocalDate) = d >= from && d < until

    companion object {
        fun of(span: Span, day: LocalDate) = Period(
            span,
            when (span) {
                Span.WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                Span.MONTH -> day.withDayOfMonth(1)
                Span.YEAR -> day.withDayOfYear(1)
            },
        )
    }
}

data class PeriodStats(
    /** One a day, or one a month in a year; null for the days still to come. */
    val bars: List<Pair<LocalDate, Long?>>,
    val total: Long,
    /** A day, over the finished days there is data for; null before the first. */
    val average: Long?,
    /** The same stretch of the period before (up to the same day when this one is not over); null without data then. */
    val before: Long?,
)

enum class RecordKind { STEPS_DAY, STEPS_WEEK, STEPS_MONTH, GOAL_STREAK, FOOT_DAY, RUN_1K, RUN_5K, RUN_10K, RUN_HALF, RUN_FULL, RUN_LONGEST, WALK_LONGEST, BIKE_LONGEST }

/** [value]: steps, days, metres, or seconds for a fastest time. [day]: when, or its first day. */
data class Record(val kind: RecordKind, val value: Long, val day: LocalDate, val tripId: String? = null)

object Active {
    /** Steps a minute while running: what a run takes off the steps that were walked. */
    private const val RUN_CADENCE = 165
    /** Walking stride as a share of height. */
    private const val STRIDE = 0.414
    const val DEFAULT_HEIGHT_CM = 170

    fun dayOf(t: Trip, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t.start).atZone(zone).toLocalDate()

    fun days(trips: List<Trip>, steps: Map<LocalDate, Long>, heightCm: Int, zone: ZoneId): Map<LocalDate, ActiveDay> {
        class Sum(var walkM: Double = 0.0, var runM: Int = 0, var runS: Int = 0, var bikeM: Double = 0.0, var activeS: Int = 0)
        val sums = HashMap<LocalDate, Sum>()
        for (t in trips) {
            if (t.excluded) continue
            val s = sums.getOrPut(dayOf(t, zone)) { Sum() }
            val run = Runs.of(t)
            val byUser = t.modeByUser != null && t.modeByUser != t.mode
            // The legs' metres carry the trembling of each position; the trip's do not.
            val scale = (t.distanceM.toDouble() / t.legs.sumOf { it.distanceM }.coerceAtLeast(1)).coerceAtMost(1.0)
            fun legs(m: Mode) = t.legs.filter { it.mode == m }
            when {
                byUser && t.modeByUser == Mode.WALK -> { s.walkM += t.distanceM; s.activeS += t.durationS }
                byUser && t.modeByUser == Mode.BIKE -> { s.bikeM += t.distanceM; s.activeS += t.durationS }
                byUser && run != null -> { s.runM += run.info.distanceM; s.runS += run.info.durationS; s.activeS += run.info.durationS }
                else -> {
                    val inRun = run?.info?.let { it.fromS..it.fromS + it.durationS }
                    val walked = legs(Mode.WALK).filter { inRun == null || (it.fromS + it.toS) / 2 !in inRun } + if (run == null) legs(Mode.RUN) else emptyList()
                    s.walkM += walked.sumOf { it.distanceM } * scale
                    s.bikeM += legs(Mode.BIKE).sumOf { it.distanceM } * scale
                    s.activeS += (walked + legs(Mode.BIKE)).sumOf { it.durationS }
                    if (run != null) { s.runM += run.info.distanceM; s.runS += run.info.durationS; s.activeS += run.info.durationS }
                }
            }
        }
        val stride = heightCm / 100.0 * STRIDE
        return (sums.keys + steps.keys).associateWith { d ->
            val s = sums[d] ?: Sum()
            val n = steps[d] ?: 0
            val stepped = (n - s.runS / 60 * RUN_CADENCE).coerceAtLeast(0) * stride
            ActiveDay(n, s.runM + maxOf(s.walkM, stepped).roundToInt(), s.runM, s.bikeM.roundToInt(), s.activeS)
        }
    }

    fun value(d: ActiveDay?, m: ActiveMeasure): Long = when (m) {
        ActiveMeasure.STEPS -> d?.steps ?: 0
        ActiveMeasure.FOOT -> (d?.footM ?: 0).toLong()
        ActiveMeasure.RUN -> (d?.runM ?: 0).toLong()
        ActiveMeasure.BIKE -> (d?.bikeM ?: 0).toLong()
        ActiveMeasure.TIME -> (d?.activeS ?: 0).toLong()
    }

    fun period(days: Map<LocalDate, ActiveDay>, p: Period, m: ActiveMeasure, today: LocalDate): PeriodStats {
        fun sum(from: LocalDate, until: LocalDate) = days.entries.sumOf { (d, a) -> if (d >= from && d < until) value(a, m) else 0L }
        val bars = if (p.span == Span.YEAR) (0L..11L).map { p.from.plusMonths(it) }.map { it to if (it > today) null else sum(it, it.plusMonths(1)) }
        else generateSequence(p.from) { it.plusDays(1) }.takeWhile { it < p.until }.map { it to if (it > today) null else value(days[it], m) }.toList()
        val first = days.keys.minOrNull()
        val from = maxOf(p.from, first ?: p.from)
        val over = minOf(p.until, today)
        val n = ChronoUnit.DAYS.between(from, over)
        val prev = p.move(-1)
        val prevUntil = if (today in p) minOf(prev.from.plusDays(ChronoUnit.DAYS.between(p.from, today) + 1), prev.until) else prev.until
        return PeriodStats(
            bars, sum(p.from, p.until),
            if (first == null || n <= 0) null else sum(from, over) / n,
            // Half a period of data is no period to be compared with.
            if (first == null || first > prev.from) null else sum(prev.from, prevUntil),
        )
    }

    /** Days in a row with the goal reached, up to today (which breaks nothing while it is not over). */
    fun streak(days: Map<LocalDate, ActiveDay>, goal: Int, today: LocalDate): Int {
        fun met(d: LocalDate) = (days[d]?.steps ?: 0) >= goal
        var d = if (met(today)) today else today.minusDays(1)
        var n = 0
        while (met(d)) { n++; d = d.minusDays(1) }
        return n
    }

    fun records(days: Map<LocalDate, ActiveDay>, trips: List<Trip>, goal: Int, zone: ZoneId): List<Record> {
        val out = ArrayList<Record>()
        fun best(kind: RecordKind, m: Map<LocalDate, Long>) { m.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.let { out += Record(kind, it.value, it.key) } }
        val steps = days.mapValues { it.value.steps }
        best(RecordKind.STEPS_DAY, steps)
        best(RecordKind.STEPS_WEEK, steps.entries.groupBy { Period.of(Span.WEEK, it.key).from }.mapValues { (_, l) -> l.sumOf { it.value } })
        best(RecordKind.STEPS_MONTH, steps.entries.groupBy { YearMonth.from(it.key).atDay(1) }.mapValues { (_, l) -> l.sumOf { it.value } })
        val streaks = HashMap<LocalDate, Long>()
        var first: LocalDate? = null
        var last: LocalDate? = null
        for (d in steps.keys.filter { steps.getValue(it) >= goal }.sorted()) {
            if (last == null || last.plusDays(1) != d) first = d
            streaks[first!!] = (streaks[first] ?: 0) + 1
            last = d
        }
        best(RecordKind.GOAL_STREAK, streaks)
        best(RecordKind.FOOT_DAY, days.mapValues { it.value.footM.toLong() })
        val runs = Runs.all(trips)
        for ((kind, d) in listOf(RecordKind.RUN_1K, RecordKind.RUN_5K, RecordKind.RUN_10K, RecordKind.RUN_HALF, RecordKind.RUN_FULL).zip(Runs.DISTANCES)) {
            runs.filter { d in it.info.best }.minByOrNull { it.info.best.getValue(d) }?.let { out += Record(kind, it.info.best.getValue(d).toLong(), dayOf(it.trip, zone), it.trip.id) }
        }
        runs.maxByOrNull { it.info.distanceM }?.let { out += Record(RecordKind.RUN_LONGEST, it.info.distanceM.toLong(), dayOf(it.trip, zone), it.trip.id) }
        for ((kind, mode) in listOf(RecordKind.WALK_LONGEST to Mode.WALK, RecordKind.BIKE_LONGEST to Mode.BIKE)) {
            trips.filter { !it.excluded && it.effectiveMode == mode }.maxByOrNull { it.distanceM }?.let { out += Record(kind, it.distanceM.toLong(), dayOf(it, zone), it.id) }
        }
        return out
    }
}
