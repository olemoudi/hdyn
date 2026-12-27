package es.makensi.hdyn.ui.routes

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Leave
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.clockOfMinute
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.components.variantName

/** When to leave to be there in time, by the user's own trips. [onClick]: null on the route's own screen. */
@Composable
fun LeaveCard(l: Leave, tomorrow: Boolean, onClick: (() -> Unit)?) {
    val is24 = DateFormat.is24HourFormat(LocalContext.current)
    var asking by rememberSaveable { mutableStateOf(false) }
    HCard(onClick = onClick) {
        Text(
            stringResource(if (tomorrow) R.string.leave_tomorrow else R.string.leave_at, clockOfMinute(l.leaveMinute, is24)),
            style = MaterialTheme.typography.titleLarge,
        )
        val route = stringResource(R.string.route_from_to, placeName(l.route.from), placeName(l.route.to))
        val arrive = clockOfMinute(l.arriveMinute, is24)
        Text(
            if (l.nineInTen) stringResource(R.string.leave_sure, route, arrive) else stringResource(R.string.leave_few, route, arrive, duration(l.takesS)),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(R.string.leave_basis, variantName(l.variant), l.n) +
                if (l.variant.mode == Mode.WALK || l.variant.mode == Mode.RUN || l.variant.mode == Mode.BIKE) "" else " " + stringResource(R.string.leave_traffic),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { asking = true }) { Text(stringResource(R.string.leave_change)) }
    }
    if (asking) ArriveDialog(l, is24) { asking = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArriveDialog(l: Leave, is24: Boolean, onDismiss: () -> Unit) {
    val c = LocalContext.current.container
    val time = rememberTimePickerState(l.arriveMinute / 60 % 24, l.arriveMinute % 60, is24)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.leave_dialog_title)) },
        text = { TimeInput(time) },
        confirmButton = {
            TextButton(onClick = { c.edit("arrival time") { setArriveBy(l.route.key, time.hour * 60 + time.minute) }; onDismiss() }) { Text(stringResource(R.string.leave_save)) }
        },
        dismissButton = {
            Row {
                if (l.arriveByUser) TextButton(onClick = { c.edit("usual arrival time") { setArriveBy(l.route.key, null) }; onDismiss() }) { Text(stringResource(R.string.leave_usual)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
