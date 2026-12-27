package es.makensi.hdyn.ui.settings

import es.makensi.hdyn.ui.components.clock
import es.makensi.hdyn.ui.components.shortDate
import es.makensi.hdyn.ui.components.NavRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.res.pluralStringResource
import es.makensi.hdyn.core.battery.BatteryCost
import es.makensi.hdyn.core.battery.PowerLevel
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import es.makensi.hdyn.BuildConfig
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.diag.collectDiagnostics
import es.makensi.hdyn.diag.render
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.ConfirmDialog
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.batteryPct
import es.makensi.hdyn.ui.components.SwitchRow
import es.makensi.hdyn.ui.explore.Picker
import es.makensi.hdyn.ui.explore.locale
import es.makensi.hdyn.ui.home.SetupStep
import es.makensi.hdyn.ui.home.setupDone
import es.makensi.hdyn.ui.home.stepTitle
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

private val GOALS = (3_000..20_000 step 500).toList()
private val HEIGHTS = (140..210).toList()

@Composable
fun SettingsScreen(nav: Nav) {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsState()
    var confirmDemo by remember { mutableStateOf(false) }

    SettingsPage(stringResource(R.string.tab_settings), onBack = nav::back) {
        SectionTitle(stringResource(R.string.set_tracking))
        HCard {
            SwitchRow(stringResource(R.string.set_paused), stringResource(R.string.set_paused_sub), s.trackingPaused) { v -> scope.launch { c.setPaused(v) } }
            Text(stringResource(R.string.set_power), style = MaterialTheme.typography.bodyLarge)
            val capacity = remember { c.ledger.capacityMah() }
            for (level in PowerLevel.entries) {
                val (name, what) = when (level) {
                    PowerLevel.LOW -> R.string.power_low to R.string.power_low_sub
                    PowerLevel.MEDIUM -> R.string.power_medium to R.string.power_medium_sub
                    PowerLevel.HIGH -> R.string.power_high to R.string.power_high_sub
                }
                Row(
                    Modifier.fillMaxWidth().selectable(selected = s.power == level, role = androidx.compose.ui.semantics.Role.RadioButton) {
                        scope.launch { c.settings.update { it.copy(power = level) } }
                    }.padding(vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.power == level, onClick = null)
                    Column(Modifier.padding(start = Spacing.s)) {
                        Text(stringResource(R.string.power_line, stringResource(name), batteryPct(BatteryCost.worstDayPct(level, capacity))), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(what, level.gpsBudgetMin), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text(stringResource(R.string.set_power_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SwitchRow(stringResource(R.string.set_notify), stringResource(R.string.set_notify_sub), s.tripEndNote) { v -> scope.launch { c.settings.update { it.copy(tripEndNote = v) } } }
            SwitchRow(stringResource(R.string.set_notify_insights), stringResource(R.string.set_notify_insights_sub), s.notifyInsights) { v -> scope.launch { c.settings.update { it.copy(notifyInsights = v) } } }
        }

        SectionTitle(stringResource(R.string.tab_activity))
        HCard {
            Picker(stringResource(R.string.set_goal), GOALS, s.stepGoal, { stringResource(R.string.steps_n, "%,d".format(locale(), it)) }) { v -> scope.launch { c.settings.update { it.copy(stepGoal = v) } } }
            Picker(stringResource(R.string.set_height), HEIGHTS, s.heightCm, { stringResource(R.string.fmt_cm, it) }) { v -> scope.launch { c.settings.update { it.copy(heightCm = v) } } }
            Text(stringResource(R.string.set_height_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionTitle(stringResource(R.string.set_permissions))
        PermissionsCard()

        SectionTitle(stringResource(R.string.set_transit))
        HCard {
            SwitchRow(stringResource(R.string.set_transit_switch), stringResource(R.string.set_transit_sub), s.transitStops) { v ->
                scope.launch { c.settings.update { it.copy(transitStops = v) } }
            }
            Text(stringResource(R.string.set_transit_tiles, c.stops.tileCount()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionTitle(stringResource(R.string.set_map))
        HCard {
            SwitchRow(stringResource(R.string.set_map_switch), stringResource(R.string.set_map_sub), s.mapTiles) { v ->
                scope.launch {
                    c.settings.update { it.copy(mapTiles = v) }
                    if (!v) withContext(Dispatchers.IO) { es.makensi.hdyn.ui.map.OsmSetup.clearCache(ctx) }
                }
            }
        }

        SectionTitle(stringResource(R.string.set_compare))
        HCard {
            var ask by remember { mutableStateOf(false) }
            if (ask) es.makensi.hdyn.ui.routes.CompareConsent(onDismiss = { ask = false })
            SwitchRow(stringResource(R.string.set_mapcmp_switch), stringResource(R.string.set_mapcmp_sub), s.compareWithMap) { v ->
                if (v) ask = true else c.edit("compare with map off") { setCompareWithMap(false) }
            }
            var askTransit by remember { mutableStateOf(false) }
            if (askTransit) es.makensi.hdyn.ui.routes.TransitConsent(onDismiss = { askTransit = false })
            SwitchRow(stringResource(R.string.set_trcmp_switch), stringResource(R.string.set_trcmp_sub), s.compareTransit) { v ->
                if (v) askTransit = true else c.edit("compare with transit off") { setCompareTransit(false) }
            }
        }

        SectionTitle(stringResource(R.string.set_app))
        HCard {
            NavRow(
                stringResource(R.string.set_backup),
                backupProblemText(s.lastBackupError) ?: if (s.lastBackupAt > 0) stringResource(R.string.backup_last, shortDate(s.lastBackupAt), clock(s.lastBackupAt)) else stringResource(R.string.backup_never),
                alert = s.lastBackupError != null,
            ) { nav.open(Detail.Backup) }
            NavRow(stringResource(R.string.sto_title), stringResource(R.string.sto_row_hint)) { nav.open(Detail.Storage) }
            val (updates, blocked) = updatesSummary()
            NavRow(stringResource(R.string.update_title), updates, alert = blocked) { nav.open(Detail.Updates) }
            NavRow(stringResource(R.string.diag_title), stringResource(R.string.diag_row_hint)) { nav.open(Detail.Diagnostics) }
        }

        if (BuildConfig.DEBUG) {
            SectionTitle(stringResource(R.string.set_demo))
            HCard {
                Text(stringResource(R.string.set_demo_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { confirmDemo = true }) { Text(stringResource(R.string.set_demo_load)) }
            }
        }

        SectionTitle(stringResource(R.string.set_about))
        HCard {
            NavRow(stringResource(R.string.news_title), stringResource(R.string.set_version) + " ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") { nav.open(Detail.News) }
            Text(stringResource(R.string.set_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (confirmDemo) {
        ConfirmDialog(
            stringResource(R.string.set_demo_load), stringResource(R.string.set_demo_confirm), stringResource(R.string.set_demo_replace),
            onConfirm = {
                scope.launch {
                    val zone = ZoneId.systemDefault()
                    val k = withContext(Dispatchers.Default) {
                        val (inputs, _) = Simulator.generate(LocalDate.now().minusDays(140), 140, zone, sport = true)
                        Simulator.run(inputs, zone).first
                    }
                    c.knowledge.replace { k }
                    // Demo steps for the statistics screen: ~400 days, busier weekdays, a summer dip.
                    val rnd = java.util.Random(7)
                    c.steps.restore((0L..400L).associate { back ->
                        val d = LocalDate.now().minusDays(back)
                        val base = if (d.dayOfWeek.value <= 5) 8_500 else 6_000
                        val season = if (d.monthValue in 7..8) -1_500 else 0
                        d.toString() to (base + season + rnd.nextGaussian() * 2_000).toLong().coerceAtLeast(500)
                    })
                }
            },
            onDismiss = { confirmDemo = false },
        )
    }
}

@Composable
private fun PermissionsCard() {
    val ctx = LocalContext.current
    val c = ctx.container
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val done = remember(tick) { setupDone(ctx) }
    HCard {
        // What is missing gets a row and its button; what is granted, one line.
        val missing = SetupStep.entries.filter { done[it] != true }
        for (step in missing) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Icon(
                    Icons.Outlined.ErrorOutline, contentDescription = stringResource(R.string.state_pending),
                    tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp),
                )
                Text(stringResource(stepTitle(step)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text(stringResource(R.string.fix)) }
            }
        }
        if (missing.isEmpty()) {
            Text(stringResource(R.string.perms_all), style = MaterialTheme.typography.bodyMedium)
        } else if (missing.size < SetupStep.entries.size) {
            val granted = (SetupStep.entries - missing.toSet()).map { stringResource(stepTitle(it)) }
            Text(stringResource(R.string.perms_granted, granted.joinToString(", ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(stringResource(R.string.set_ledger_title), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Spacing.s))
        val sum = remember(tick) { c.ledger.summary() }
        val today = remember(tick) { c.ledger.day() }
        if (sum.days == 0) {
            Text(stringResource(R.string.set_ledger_nodata), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(stringResource(R.string.set_ledger_avg, batteryPct(sum.avgPct)), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            Text(pluralStringResource(R.plurals.set_ledger_days, sum.days, sum.days), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            sum.maxDay?.let { d ->
                val day = d.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMM", java.util.Locale.getDefault()))
                Text(stringResource(R.string.set_ledger_max, batteryPct(sum.maxPct), day), style = MaterialTheme.typography.bodyMedium)
            }
            Text(stringResource(R.string.set_ledger_today, batteryPct(sum.todayPct), (today.gpsS / 60).toInt(), c.settings.value.gpsBudgetMin), style = MaterialTheme.typography.bodyMedium)
            sum.phonePctPerDay?.let {
                Text(stringResource(R.string.set_ledger_phone, batteryPct(it), sum.observedH.toInt()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(stringResource(R.string.set_ledger_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Settings → Diagnostics, with the tracker's own sections. */
@Composable
fun DiagnosticsRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    DiagnosticsScreen(
        buildReport = {
            collectDiagnostics(ctx.applicationContext as Application, listOf("watchdog", "backup-daily", "update-periodic", "roads-daily", "timetables-daily"), c::diagSections).render()
        },
        onBack = onBack,
    )
}
