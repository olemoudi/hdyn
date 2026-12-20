package es.makensi.hdyn.ui.settings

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
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import es.makensi.hdyn.ui.components.InfoRow
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.SwitchRow
import es.makensi.hdyn.ui.home.SetupStep
import es.makensi.hdyn.ui.home.setupDone
import es.makensi.hdyn.ui.home.stepTitle
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun SettingsScreen(nav: Nav) {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsState()
    var budget by remember(s.gpsBudgetMin) { mutableFloatStateOf(s.gpsBudgetMin.toFloat()) }
    var confirmDemo by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l)) {
        Text(stringResource(R.string.tab_settings), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = Spacing.xl))

        SectionTitle(stringResource(R.string.set_tracking))
        HCard {
            SwitchRow(stringResource(R.string.set_paused), stringResource(R.string.set_paused_sub), s.trackingPaused) { v -> scope.launch { c.setPaused(v) } }
            Text(stringResource(R.string.set_budget, budget.toInt()), style = MaterialTheme.typography.bodyLarge)
            Slider(
                value = budget, onValueChange = { budget = it }, valueRange = 30f..180f, steps = 9,
                onValueChangeFinished = { scope.launch { c.settings.update { it.copy(gpsBudgetMin = budget.toInt()) } } },
            )
            Text(stringResource(R.string.set_budget_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SwitchRow(stringResource(R.string.set_notify), stringResource(R.string.set_notify_sub), s.notifyTripEnd) { v -> scope.launch { c.settings.update { it.copy(notifyTripEnd = v) } } }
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

        SectionTitle(stringResource(R.string.set_backup))
        BackupSection()

        SectionTitle(stringResource(R.string.set_updates))
        HCard { UpdatesSection() }

        SectionTitle(stringResource(R.string.set_diagnostics))
        HCard(onClick = { nav.open(Detail.Diagnostics) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.diag_title), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.diag_row_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
            }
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
            InfoRow(stringResource(R.string.set_version), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            Text(stringResource(R.string.set_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(Spacing.xxl))
    }

    if (confirmDemo) {
        ConfirmDialog(
            stringResource(R.string.set_demo_load), stringResource(R.string.set_demo_confirm), stringResource(R.string.set_demo_replace),
            onConfirm = {
                scope.launch {
                    val zone = ZoneId.systemDefault()
                    val k = withContext(Dispatchers.Default) {
                        val (inputs, _) = Simulator.generate(LocalDate.now().minusDays(42), 42, zone)
                        Simulator.run(inputs, zone).first
                    }
                    c.knowledge.replace(k)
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
        for (step in SetupStep.entries) {
            val ok = done[step] == true
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Icon(
                    if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                    contentDescription = stringResource(if (ok) R.string.state_done else R.string.state_pending),
                    tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Text(stringResource(stepTitle(step)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (!ok) {
                    TextButton(onClick = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }) { Text(stringResource(R.string.fix)) }
                }
            }
        }
        Text(stringResource(R.string.set_ledger_title), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Spacing.s))
        val days = remember(tick) { c.ledger.lastDays(7) }
        for (d in days) {
            InfoRow(
                d.date.toString(),
                stringResource(R.string.set_ledger_row, (d.gpsS / 60).toInt(), (d.netS / 60).toInt(), d.probes),
            )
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
            collectDiagnostics(ctx.applicationContext as Application, listOf("watchdog", "backup-daily", "update-periodic"), c::diagSections).render()
        },
        onBack = onBack,
    )
}
