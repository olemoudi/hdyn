package es.makensi.hdyn.ui.home

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.launch

enum class SetupStep { LOCATION, BACKGROUND, ACTIVITY, NOTIFICATIONS, BATTERY }

/** Which steps are done, read fresh (on resume, after every grant). */
fun setupDone(ctx: android.content.Context): Map<SetupStep, Boolean> = mapOf(
    SetupStep.LOCATION to Permissions.fine(ctx),
    SetupStep.BACKGROUND to Permissions.background(ctx),
    SetupStep.ACTIVITY to Permissions.activity(ctx),
    SetupStep.NOTIFICATIONS to Permissions.notifications(ctx),
    SetupStep.BATTERY to Permissions.batteryExempt(ctx),
)

/**
 * The permissions HDYN needs, one at a time and in order: each step explains why before asking.
 * Hidden once everything is granted.
 */
@SuppressLint("BatteryLife")
@Composable
fun SetupCard() {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val done = remember(tick) { setupDone(ctx) }
    val locationOn = remember(tick) { Permissions.locationOn(ctx) }
    fun refresh() {
        tick++
        if (Permissions.canTrack(ctx)) scope.launch { c.armTracking() }
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    val one = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }

    val next = SetupStep.entries.firstOrNull { done[it] == false }
    AnimatedVisibility(visible = next != null || !locationOn) {
        HCard {
            Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.titleMedium)
            if (!locationOn) {
                Text(stringResource(R.string.setup_location_off), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Button(onClick = { settingsLauncher.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }) { Text(stringResource(R.string.setup_turn_on)) }
            }
            for (step in SetupStep.entries) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    val ok = done[step] == true
                    Icon(
                        if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = stringResource(if (ok) R.string.state_done else R.string.state_pending),
                        tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(stringResource(stepTitle(step)), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (next != null) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(stringResource(stepWhy(next)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = {
                        when (next) {
                            SetupStep.LOCATION -> perms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            SetupStep.BACKGROUND -> one.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                            SetupStep.ACTIVITY -> one.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                            SetupStep.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= 33) one.launch(Manifest.permission.POST_NOTIFICATIONS)
                            SetupStep.BATTERY -> settingsLauncher.launch(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
                            )
                        }
                    }) { Text(stringResource(stepAction(next))) }
                }
            }
        }
    }
}

fun stepTitle(s: SetupStep) = when (s) {
    SetupStep.LOCATION -> R.string.step_location
    SetupStep.BACKGROUND -> R.string.step_background
    SetupStep.ACTIVITY -> R.string.step_activity
    SetupStep.NOTIFICATIONS -> R.string.step_notifications
    SetupStep.BATTERY -> R.string.step_battery
}

private fun stepWhy(s: SetupStep) = when (s) {
    SetupStep.LOCATION -> R.string.step_location_why
    SetupStep.BACKGROUND -> R.string.step_background_why
    SetupStep.ACTIVITY -> R.string.step_activity_why
    SetupStep.NOTIFICATIONS -> R.string.step_notifications_why
    SetupStep.BATTERY -> R.string.step_battery_why
}

private fun stepAction(s: SetupStep) = when (s) {
    SetupStep.BACKGROUND -> R.string.step_background_action
    SetupStep.BATTERY -> R.string.step_battery_action
    else -> R.string.step_allow
}
