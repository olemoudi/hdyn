package es.makensi.hdyn.ui.activity

import es.makensi.hdyn.ui.loaded
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.activity.Active
import es.makensi.hdyn.core.activity.ActiveDay
import es.makensi.hdyn.core.activity.ActiveMeasure
import es.makensi.hdyn.core.activity.Period
import es.makensi.hdyn.core.activity.Record
import es.makensi.hdyn.core.activity.RecordKind
import es.makensi.hdyn.core.activity.Run
import es.makensi.hdyn.core.activity.Runs
import es.makensi.hdyn.core.activity.Span
import es.makensi.hdyn.core.analysis.Explore
import es.makensi.hdyn.core.analysis.Paths
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.tracking.StepCounter
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.ModeBadge
import es.makensi.hdyn.ui.components.NavRow
import es.makensi.hdyn.ui.components.ScreenTitle
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.minSec
import es.makensi.hdyn.ui.components.pace
import es.makensi.hdyn.ui.components.tripDay
import es.makensi.hdyn.ui.explore.Picker
import es.makensi.hdyn.ui.explore.locale
import es.makensi.hdyn.ui.map.DrawnTrips
import es.makensi.hdyn.ui.map.TripsMapCard
import es.makensi.hdyn.ui.map.drawnPlaces
import es.makensi.hdyn.ui.theme.Numeric
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val FIRST_RUNS = 5
private val BODY = setOf(Mode.WALK, Mode.RUN, Mode.BIKE)

private data class Body(val days: Map<LocalDate, ActiveDay>, val runs: List<Run>, val records: List<Record>, val streak: Int)

/** What the body did: today, a period to look through, the runs, where, and the records. */
@Composable
fun ActivityScreen(nav: Nav) {
    val ctx = LocalContext.current
    val c = ctx.container
    val analysis by c.analysis.collectAsState()
    val settings by c.settings.flow.collectAsState()
    val steps by c.steps.flow.collectAsState()
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    var span by rememberSaveable { mutableStateOf(Span.WEEK) }
    var back by rememberSaveable { mutableIntStateOf(0) }
    var measure by rememberSaveable { mutableStateOf(ActiveMeasure.STEPS) }
    var allRuns by rememberSaveable { mutableStateOf(false) }
    val period = Period.of(span, today).move(-back.toLong())

    val body by loaded("body", analysis.knowledge, analysis.ready, steps, settings.stepGoal, settings.heightCm, today) {
        if (!analysis.ready) null else withContext(Dispatchers.Default) {
            val trips = analysis.knowledge.trips
            val days = Active.days(trips, steps, settings.heightCm, zone)
            Body(days, Runs.all(trips), Active.records(days, trips, settings.stepGoal, zone), Active.streak(days, settings.stepGoal, today))
        }
    }
    val drawn by loaded("drawn", analysis.knowledge, analysis.ready, period) {
        if (!analysis.ready) null else withContext(Dispatchers.Default) {
            val trips = analysis.knowledge.trips.filter { Paths.family(it.effectiveMode) in BODY && Active.dayOf(it, zone) in period }
            period to DrawnTrips.of(Explore.lines(trips, emptyList(), everyTrip = true))
        }
    }

    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
        item(key = "title") { ScreenTitle(stringResource(R.string.tab_activity)) }
        val b = body ?: return@LazyColumn
        item(key = "today") { TodayCard(b.days[today] ?: ActiveDay(), settings.stepGoal, b.streak) }
        item(key = "span") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = Spacing.s)) {
                Span.entries.forEachIndexed { i, s ->
                    SegmentedButton(
                        selected = s == span, onClick = { span = s; back = 0; allRuns = false }, shape = SegmentedButtonDefaults.itemShape(i, Span.entries.size), icon = {},
                    ) { Text(stringResource(spanLabel(s)), maxLines = 1) }
                }
            }
        }
        item(key = "period") {
            val first = b.days.keys.minOrNull() ?: today
            PeriodCard(
                b.days, period, measure, settings.stepGoal, today,
                onMeasure = { measure = it }, onBack = { back++; allRuns = false }.takeIf { period.from > first }, onNext = { back--; allRuns = false }.takeIf { back > 0 },
            )
        }

        val runs = b.runs.filter { Active.dayOf(it.trip, zone) in period }
        item(key = "runs") { SectionTitle(stringResource(R.string.act_runs)) }
        if (runs.isEmpty()) item(key = "no-runs") {
            Text(stringResource(R.string.act_runs_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            item(key = "runs-sum") {
                val m = runs.sumOf { it.info.distanceM.toLong() }
                val s = runs.sumOf { it.info.durationS.toLong() }
                Text(
                    pluralStringResource(R.plurals.act_runs_sum, runs.size, runs.size, distance(m.toInt()), pace((s * 1000 / m).toInt())),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(if (allRuns) runs else runs.take(FIRST_RUNS), key = { it.trip.id }) { r -> RunRow(r) { nav.open(Detail.TripD(r.trip.id)) } }
            if (!allRuns && runs.size > FIRST_RUNS) item(key = "runs-all") {
                TextButton(onClick = { allRuns = true }) { Text(stringResource(R.string.act_runs_all, runs.size)) }
            }
        }

        drawn?.takeIf { it.second.lines.isNotEmpty() }?.let { (of, d) ->
            item(key = "map-title") { SectionTitle(stringResource(R.string.act_map)) }
            item(key = "map") {
                val ends = remember(d) { d.lines.flatMap { listOf(it.source.trip.fromPlace, it.source.trip.toPlace) }.toSet() }
                TripsMapCard(
                    of, d, drawnPlaces(analysis.knowledge.places.filter { it.id in ends && !it.ignored && Places.isKnown(it) }),
                    onPlace = { nav.open(Detail.PlaceD(it)) }, onLine = { nav.open(Detail.TripD(it.trip.id)) },
                )
            }
        }

        item(key = "records") { SectionTitle(stringResource(R.string.act_records)) }
        if (b.records.isEmpty()) item(key = "no-records") {
            Text(stringResource(R.string.act_records_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else item(key = "records-list") {
            HCard { Column { b.records.forEach { r -> RecordRow(r, r.tripId?.let { id -> { nav.open(Detail.TripD(id)) } }) } } }
        }
        item(key = "steps") { NavRow(stringResource(R.string.act_steps_more), stringResource(R.string.act_steps_more_sub)) { nav.open(Detail.Steps) } }
        item(key = "how") { Text(stringResource(R.string.act_how), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        item { Spacer(Modifier.height(Spacing.xl)) }
    }
}

@Composable
private fun TodayCard(d: ActiveDay, goal: Int, streak: Int) {
    val ctx = LocalContext.current
    val problem = when {
        !StepCounter.available(ctx) -> R.string.steps_no_sensor
        !Permissions.activity(ctx) -> R.string.steps_no_permission_body
        else -> null
    }
    HCard {
        Text(stringResource(R.string.steps_n, "%,d".format(locale(), d.steps)), style = MaterialTheme.typography.headlineSmall)
        LinearProgressIndicator(
            progress = { (d.steps.toFloat() / goal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(Spacing.s),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {},
        )
        val of = stringResource(R.string.act_today_of, "%,d".format(locale(), goal))
        Text(
            if (streak > 1) of + " · " + pluralStringResource(R.plurals.act_streak, streak, streak) else of,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        problem?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth().padding(top = Spacing.xs), horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Figure(stringResource(R.string.act_foot), distance(d.footM), Modifier.weight(1f))
            Figure(stringResource(R.string.act_time), duration(d.activeS), Modifier.weight(1f))
            if (d.runM > 0) Figure(stringResource(R.string.act_run), distance(d.runM), Modifier.weight(1f))
            else if (d.bikeM > 0) Figure(stringResource(R.string.act_bike), distance(d.bikeM), Modifier.weight(1f))
        }
    }
}

@Composable
internal fun Figure(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleMedium.merge(Numeric))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PeriodCard(
    days: Map<LocalDate, ActiveDay>, period: Period, measure: ActiveMeasure, goal: Int, today: LocalDate,
    onMeasure: (ActiveMeasure) -> Unit, onBack: (() -> Unit)?, onNext: (() -> Unit)?,
) {
    val p = remember(days, period, measure, today) { Active.period(days, period, measure, today) }
    var picked by rememberSaveable(period.toString()) { mutableStateOf<Int?>(null) }
    HCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onBack?.invoke() }, enabled = onBack != null) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, stringResource(R.string.period_prev)) }
            Text(periodName(period), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            IconButton(onClick = { onNext?.invoke() }, enabled = onNext != null) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, stringResource(R.string.period_next)) }
        }
        Picker(stringResource(R.string.pick_measure), ActiveMeasure.entries, measure, { stringResource(measureLabel(it)) }, onPick = onMeasure)
        // The bar touched, or the whole period: the same two lines, so the chart does not move.
        val bar = picked?.let { p.bars.getOrNull(it) }?.takeIf { it.second != null }
        Column {
            Text(amount(measure, bar?.second ?: p.total), style = MaterialTheme.typography.headlineSmall)
            Text(
                if (bar != null) barName(period.span, bar.first) else p.average?.let { stringResource(R.string.act_average, amount(measure, it)) } ?: "",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, minLines = 1,
            )
        }
        BarChart(
            p.bars.map { it.second }, axis(period, p.bars.map { it.first }), goal = goal.toLong().takeIf { measure == ActiveMeasure.STEPS && period.span != Span.YEAR },
            picked = picked, describe = { i -> barName(period.span, p.bars[i].first) + ": " + amount(measure, p.bars[i].second ?: 0) },
        ) { i -> picked = if (picked == i || p.bars[i].second == null) null else i }
        if (measure == ActiveMeasure.STEPS && period.span != Span.YEAR) {
            Text(stringResource(R.string.act_goal_line), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val before = p.before
        if (before != null && before != p.total) Text(
            stringResource(if (p.total > before) R.string.act_more else R.string.act_less, amount(measure, kotlin.math.abs(p.total - before))),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun RunRow(r: Run, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touch).clickable(onClick = onClick).padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        ModeBadge(Mode.RUN)
        Column(Modifier.weight(1f)) {
            Text(distance(r.info.distanceM), style = MaterialTheme.typography.bodyLarge)
            Text(tripDay(r.trip.start) + " · " + pace(r.paceS), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(minSec(r.info.durationS), style = Numeric)
    }
}

@Composable
private fun RecordRow(r: Record, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touch).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = Spacing.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(recordLabel(r.kind)), style = MaterialTheme.typography.bodyLarge)
            Text(
                when (r.kind) {
                    RecordKind.STEPS_WEEK -> periodName(Period(Span.WEEK, r.day))
                    RecordKind.STEPS_MONTH -> periodName(Period(Span.MONTH, r.day))
                    RecordKind.GOAL_STREAK -> stringResource(R.string.period_since, r.day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale())))
                    else -> r.day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale()))
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            when (r.kind) {
                RecordKind.STEPS_DAY, RecordKind.STEPS_WEEK, RecordKind.STEPS_MONTH -> "%,d".format(locale(), r.value)
                RecordKind.GOAL_STREAK -> pluralStringResource(R.plurals.days_n, r.value.toInt(), r.value.toInt())
                RecordKind.RUN_1K, RecordKind.RUN_5K, RecordKind.RUN_10K, RecordKind.RUN_HALF, RecordKind.RUN_FULL -> minSec(r.value.toInt())
                else -> distance(r.value.toInt())
            },
            style = MaterialTheme.typography.bodyLarge.merge(Numeric),
        )
        if (onClick != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        else Spacer(Modifier.padding(start = Spacing.xl))
    }
}

// ── Words ────────────────────────────────────────────────────────────────────

private fun spanLabel(s: Span) = when (s) { Span.WEEK -> R.string.span_week; Span.MONTH -> R.string.span_month; Span.YEAR -> R.string.span_year }

private fun measureLabel(m: ActiveMeasure) = when (m) {
    ActiveMeasure.STEPS -> R.string.steps_title
    ActiveMeasure.FOOT -> R.string.act_foot
    ActiveMeasure.RUN -> R.string.act_run
    ActiveMeasure.BIKE -> R.string.act_bike
    ActiveMeasure.TIME -> R.string.act_time
}

private fun recordLabel(k: RecordKind) = when (k) {
    RecordKind.STEPS_DAY -> R.string.rec_steps_day
    RecordKind.STEPS_WEEK -> R.string.rec_steps_week
    RecordKind.STEPS_MONTH -> R.string.rec_steps_month
    RecordKind.GOAL_STREAK -> R.string.rec_streak
    RecordKind.FOOT_DAY -> R.string.rec_foot_day
    RecordKind.RUN_1K -> R.string.rec_run_1k
    RecordKind.RUN_5K -> R.string.rec_run_5k
    RecordKind.RUN_10K -> R.string.rec_run_10k
    RecordKind.RUN_HALF -> R.string.rec_run_half
    RecordKind.RUN_FULL -> R.string.rec_run_full
    RecordKind.RUN_LONGEST -> R.string.rec_run_long
    RecordKind.WALK_LONGEST -> R.string.rec_walk_long
    RecordKind.BIKE_LONGEST -> R.string.rec_bike_long
}

@Composable
private fun amount(m: ActiveMeasure, v: Long): String = when (m) {
    ActiveMeasure.STEPS -> stringResource(R.string.steps_n, "%,d".format(locale(), v))
    ActiveMeasure.TIME -> duration(v)
    else -> distance(v.toInt())
}

@Composable
private fun byPattern(d: LocalDate, skeleton: String): String =
    d.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale(), skeleton), locale())).replaceFirstChar { it.titlecase(locale()) }

@Composable
private fun periodName(p: Period): String = when (p.span) {
    Span.WEEK -> stringResource(R.string.time_range, byPattern(p.from, "dMMM"), byPattern(p.until.minusDays(1), "dMMM"))
    Span.MONTH -> byPattern(p.from, "LLLLyyyy")
    Span.YEAR -> p.from.year.toString()
}

@Composable
private fun barName(s: Span, d: LocalDate): String = byPattern(d, if (s == Span.YEAR) "LLLLyyyy" else "EEEEdMMMM")

/** What stands under each bar; empty where there is no room. */
@Composable
private fun axis(p: Period, days: List<LocalDate>): List<String> = when (p.span) {
    Span.WEEK -> days.map { it.format(DateTimeFormatter.ofPattern("ccccc", locale())) }
    Span.MONTH -> days.map { if (it.dayOfMonth % 7 == 1) it.dayOfMonth.toString() else "" }
    Span.YEAR -> days.map { it.format(DateTimeFormatter.ofPattern("LLLLL", locale())) }
}
