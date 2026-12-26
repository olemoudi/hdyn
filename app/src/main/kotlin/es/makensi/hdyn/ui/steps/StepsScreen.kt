package es.makensi.hdyn.ui.steps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.steps.StepStats
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.tracking.StepCounter
import es.makensi.hdyn.ui.components.EmptyState
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InfoRow
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.theme.Spacing
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

private fun n(v: Long?): String = v?.let { NumberFormat.getIntegerInstance().format(it) } ?: "–"

/** Today's steps against the usual, for Home; opens the statistics. */
@Composable
fun StepsCard(onOpen: () -> Unit) {
    val c = LocalContext.current.container
    val days by c.steps.flow.collectAsState()
    val s = remember(days) { StepStats.of(days, LocalDate.now()) }
    HCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            Icon(Icons.AutoMirrored.Outlined.DirectionsWalk, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.steps_today, n(s.today)), style = MaterialTheme.typography.titleMedium)
                Text(
                    s.avg30?.let { stringResource(R.string.steps_avg30, n(it)) } ?: stringResource(R.string.steps_counting_since_now),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        s.avg30?.let { avg ->
            LinearProgressIndicator(
                progress = { (s.today.toFloat() / avg.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {},
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StepsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val days by c.steps.flow.collectAsState()
    val today = LocalDate.now()
    val s = remember(days) { StepStats.of(days, today) }
    val locale = Locale.getDefault()

    Column(Modifier.fillMaxWidth()) {
        TopAppBar(
            title = { Text(stringResource(R.string.steps_title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            // Without a sensor or the permission nothing new is counted; a history (restored, or from before)
            // is still worth showing, under the reason.
            val problem = when {
                !StepCounter.available(ctx) -> R.string.steps_no_sensor to R.string.steps_no_sensor_body
                !Permissions.activity(ctx) -> R.string.steps_no_permission to R.string.steps_no_permission_body
                else -> null
            }
            if (problem != null) {
                EmptyState(Icons.AutoMirrored.Outlined.DirectionsWalk, stringResource(problem.first), stringResource(problem.second))
                if (days.isEmpty()) return@Column
            }

            // Today and the last 30 days, with the 30-day average as a dashed line.
            HCard {
                Text(stringResource(R.string.steps_today, n(s.today)), style = MaterialTheme.typography.headlineSmall)
                Text(
                    s.avg30?.let { stringResource(R.string.steps_avg30, n(it)) } ?: stringResource(R.string.steps_counting_since_now),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val values = s.last30.map { it.second }
                val max = maxOf(values.maxOrNull() ?: 0, s.avg30 ?: 0).coerceAtLeast(1)
                val bar = MaterialTheme.colorScheme.primary
                val past = MaterialTheme.colorScheme.outlineVariant
                val line = MaterialTheme.colorScheme.secondary
                Canvas(Modifier.fillMaxWidth().padding(top = Spacing.s).height(Spacing.chartHeight)) {
                    val k = values.size
                    val gap = 3.dp.toPx()
                    val w = (size.width - gap * (k - 1)) / k
                    values.forEachIndexed { i, v ->
                        val h = (size.height * v / max).coerceAtLeast(2f)
                        drawRoundRect(if (i == k - 1) bar else past, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(2.dp.toPx()))
                    }
                    s.avg30?.let { a ->
                        val y = size.height - size.height * a / max
                        drawLine(line, Offset(0f, y), Offset(size.width, y), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
                    }
                }
                Text(stringResource(R.string.steps_axis30), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            SectionTitle(stringResource(R.string.steps_totals))
            HCard {
                InfoRow(stringResource(R.string.steps_this_week), n(s.thisWeek))
                InfoRow(stringResource(R.string.steps_this_month), n(s.thisMonth))
                InfoRow(stringResource(R.string.steps_this_year), n(s.thisYear))
                InfoRow(stringResource(R.string.steps_all_time), n(s.allTime))
                s.firstDay?.let {
                    Text(
                        stringResource(R.string.steps_since, it.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            SectionTitle(stringResource(R.string.steps_averages))
            HCard {
                InfoRow(stringResource(R.string.steps_avg_7), n(s.avg7))
                InfoRow(stringResource(R.string.steps_avg_30), n(s.avg30))
                InfoRow(stringResource(R.string.steps_avg_365), n(s.avg365))
                InfoRow(stringResource(R.string.steps_avg_all), n(s.avgAll))
            }

            SectionTitle(stringResource(R.string.steps_by_weekday))
            HCard {
                val maxDay = s.byWeekday.values.filterNotNull().maxOrNull()?.coerceAtLeast(1) ?: 1
                for (d in DayOfWeek.entries) {
                    val v = s.byWeekday[d]
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                        Text(d.getDisplayName(TextStyle.SHORT, locale), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(44.dp))
                        LinearProgressIndicator(
                            progress = { (v ?: 0).toFloat() / maxDay }, modifier = Modifier.weight(1f),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {},
                        )
                        Text(n(v), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(56.dp), textAlign = TextAlign.End)
                    }
                }
                Spacer(Modifier.height(Spacing.xs))
                InfoRow(stringResource(R.string.steps_weekdays), n(s.weekdaysAvg))
                InfoRow(stringResource(R.string.steps_weekends), n(s.weekendAvg))
            }

            SectionTitle(stringResource(R.string.steps_months))
            HCard {
                val maxM = s.months.maxOf { it.total }.coerceAtLeast(1)
                val bar = MaterialTheme.colorScheme.primary
                val past = MaterialTheme.colorScheme.outlineVariant
                Canvas(Modifier.fillMaxWidth().height(Spacing.chartHeight)) {
                    val k = s.months.size
                    val gap = 6.dp.toPx()
                    val w = (size.width - gap * (k - 1)) / k
                    s.months.forEachIndexed { i, m ->
                        val h = (size.height * m.total / maxM).coerceAtLeast(2f)
                        drawRoundRect(if (i == k - 1) bar else past, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    s.months.forEach { m ->
                        Text(
                            m.month.month.getDisplayName(TextStyle.NARROW, locale), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                        )
                    }
                }
                for (m in s.months.reversed().filter { it.total > 0 }) {
                    InfoRow(
                        m.month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) } + " " + m.month.year,
                        stringResource(R.string.steps_month_row, n(m.total), n(m.avgDay)),
                    )
                }
            }

            SectionTitle(stringResource(R.string.steps_records))
            HCard {
                val dateFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                s.bestDay?.let { (d, v) -> InfoRow(stringResource(R.string.steps_best_day, d.format(dateFmt)), n(v)) }
                s.bestWeek?.let { (d, v) -> InfoRow(stringResource(R.string.steps_best_week, d.format(dateFmt)), n(v)) }
                s.bestMonth?.let { (m, v) ->
                    InfoRow(stringResource(R.string.steps_best_month, m.month.getDisplayName(TextStyle.FULL_STANDALONE, locale) + " " + m.year), n(v))
                }
                if (s.bestDay == null) Text(stringResource(R.string.steps_no_records), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(R.string.steps_how), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}
