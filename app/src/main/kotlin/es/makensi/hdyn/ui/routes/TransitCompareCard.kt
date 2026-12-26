package es.makensi.hdyn.ui.routes

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.transit.MadridTransit
import es.makensi.hdyn.core.transit.TransitAdvice
import es.makensi.hdyn.core.transit.TransitCheck
import es.makensi.hdyn.core.transit.TransitNet
import es.makensi.hdyn.ui.components.clockOfMinute
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.deltaText
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.variantName
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Public transport by the timetable next to the usual way: always the figures, and what is worth trying. */
@Composable
fun TransitCompareCard(route: Route, advice: TransitAdvice?, trying: Boolean) {
    if (!MadridTransit.covers(route.from.lat, route.from.lon) || !MadridTransit.covers(route.to.lat, route.to.lon)) return
    val ctx = LocalContext.current
    val c = ctx.container
    val settings by c.settings.flow.collectAsState()
    val checks by c.timetables.flow.collectAsState()
    var ask by remember { mutableStateOf(false) }
    if (ask) TransitConsent(onDismiss = { ask = false })
    val check = checks.firstOrNull { it.routeKey == route.key }
    HCard {
        Text(stringResource(R.string.trcmp_title), style = MaterialTheme.typography.titleMedium)
        when {
            !settings.compareTransit -> {
                Small(stringResource(R.string.trcmp_offer))
                TextButton(onClick = { ask = true }) { Text(stringResource(R.string.mapcmp_turn_on)) }
            }
            check == null -> Small(stringResource(R.string.trcmp_waiting))
            check.status == TransitCheck.Status.NO_SERVICE || advice == null -> Small(stringResource(R.string.trcmp_none))
            else -> {
                val is24 = android.text.format.DateFormat.is24HourFormat(ctx)
                Text(
                    stringResource(R.string.trcmp_total, duration(check.totalS), clockOfMinute(check.leaveMinute % 1440, is24), variantName(advice.own), duration(advice.ownS)),
                    style = MaterialTheme.typography.bodyLarge,
                )
                for (l in check.legs) {
                    Text(
                        stringResource(R.string.trcmp_ride, netName(l.net), l.line, l.from, l.to) + " · " +
                            pluralStringResource(R.plurals.trcmp_halts, l.halts, l.halts) + " · " + duration(l.rideS),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Small(stringResource(R.string.trcmp_parts, duration(check.walkS), duration(check.waitS)))
                if (advice.tried) Small(stringResource(R.string.trcmp_tried))
                advice.savedS?.let { Text(stringResource(R.string.trcmp_saves, deltaText(it)), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary) }
                check.better?.let { Text(stringResource(R.string.trcmp_better, clockOfMinute(it.minute, is24), deltaText(it.savedS)), style = MaterialTheme.typography.bodyMedium) }
                Small(stringResource(if (advice.own.mode == Mode.CAR) R.string.trcmp_caveat_car else R.string.trcmp_caveat))
                for ((net, day) in check.expired) {
                    val d = runCatching { LocalDate.parse(day).format(DateTimeFormatter.ofPattern("MMM yyyy")) }.getOrDefault(day)
                    Small(stringResource(R.string.trcmp_expired, netName(net), d))
                }
                if (check.missing.isNotEmpty()) Small(stringResource(R.string.trcmp_missing, check.missing.map { netName(it) }.joinToString(", ")))
                if (advice.savedS != null) TryButton(route, trying, Mode.TRANSIT, track = check.track, label = check.legs.map { netName(it.net) + " " + it.line }.joinToString(" + "))
            }
        }
    }
}

@Composable
private fun netName(n: TransitNet) = stringResource(
    when (n) {
        TransitNet.METRO -> R.string.net_metro
        TransitNet.LIGHT_RAIL -> R.string.net_light_rail
        TransitNet.CERCANIAS -> R.string.net_cercanias
        TransitNet.EMT -> R.string.net_emt
    },
)

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Says exactly what is downloaded, from whom and when, before anything is. */
@Composable
fun TransitConsent(onDismiss: () -> Unit) {
    val c = LocalContext.current.container
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.trcmp_title)) },
        text = { Text(stringResource(R.string.trcmp_consent)) },
        confirmButton = { TextButton(onClick = { c.edit("compare with transit on") { setCompareTransit(true) }; onDismiss() }) { Text(stringResource(R.string.mapcmp_turn_on)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
