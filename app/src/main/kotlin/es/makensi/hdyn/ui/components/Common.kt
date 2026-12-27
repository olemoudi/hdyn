package es.makensi.hdyn.ui.components

import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.R
import es.makensi.hdyn.core.battery.BatteryCost
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.ui.theme.Hdyn
import es.makensi.hdyn.ui.theme.Spacing
import es.makensi.hdyn.ui.theme.modeIcon
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// ── Formatting ───────────────────────────────────────────────────────────────

/** "23 min", "1 h 05 min". */
@Composable
fun duration(seconds: Long): String {
    val min = ((seconds + 30) / 60).coerceAtLeast(0)
    return if (min < 60) stringResource(R.string.fmt_min, min.toInt())
    else stringResource(R.string.fmt_h_min, (min / 60).toInt(), (min % 60).toInt())
}

@Composable
fun duration(seconds: Int) = duration(seconds.toLong())

/** A year's worth: whole hours, or minutes under one. */
@Composable
fun hours(seconds: Long): String = if (seconds < 3600) duration(seconds) else stringResource(R.string.fmt_h, ((seconds + 1800) / 3600).toInt())

/** Signed difference, "4 min". */
@Composable
fun deltaText(seconds: Int) = duration(kotlin.math.abs(seconds).toLong())

@Composable
fun distance(m: Int): String =
    if (m < 1000) stringResource(R.string.fmt_m, m) else stringResource(R.string.fmt_km, m / 1000.0)

/** Minutes and seconds, as runners read them: "5:42", "1:02:10". */
fun minSec(seconds: Int): String =
    if (seconds < 3600) "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
    else "%d:%02d:%02d".format(java.util.Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60)

/** "5:42 min/km". */
@Composable
fun pace(secondsPerKm: Int): String = stringResource(R.string.fmt_pace, minSec(secondsPerKm))

/** An estimated share of the battery, in the user's decimals: "0,7". */
fun batteryPct(pct: Double): String = BatteryCost.fmt(pct, java.util.Locale.getDefault())

/** Hour of the day in the device's 12/24-hour preference. */
@Composable
fun clock(epochMs: Long): String {
    val ctx = LocalContext.current
    val pattern = if (DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm a"
    return DateTimeFormatter.ofPattern(pattern).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}

fun clockOfMinute(minute: Int, is24: Boolean): String =
    if (is24) "%02d:%02d".format(minute / 60, minute % 60)
    else java.time.LocalTime.of(minute / 60 % 24, minute % 60).format(DateTimeFormatter.ofPattern("h:mm a"))

fun dayLabel(epochMs: Long): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

/** "vie, 25 dic": the day of a trip in a list that is all one route. */
@Composable
fun tripDay(epochMs: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val date = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
    val skeleton = if (date.year == java.time.LocalDate.now().year) "EEEdMMM" else "EEEdMMMyyyy"
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)
}

fun shortDate(epochMs: Long): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

@Composable
fun modeName(m: Mode): String = stringResource(
    when (m) {
        Mode.WALK -> R.string.mode_walk
        Mode.BIKE -> R.string.mode_bike
        Mode.RUN -> R.string.mode_run
        Mode.CAR, Mode.VEHICLE -> R.string.mode_car
        Mode.TRANSIT -> R.string.mode_transit
        Mode.WAIT -> R.string.mode_wait
    },
)

/** [modeName] standing alone: a chip, a legend, a bar. */
@Composable
fun modeLabel(m: Mode): String = modeName(m).replaceFirstChar { it.uppercase() }

/** A place as the user knows it: their name, its kind, or "Place 7". */
@Composable
fun placeName(p: Place?): String {
    if (p == null) return stringResource(R.string.place_unknown)
    p.name?.takeIf { it.isNotBlank() }?.let { return it }
    if (p.anchor) when (p.kind) {
        PlaceKind.HOME -> return stringResource(R.string.kind_home)
        PlaceKind.WORK -> return stringResource(R.string.kind_work)
        PlaceKind.OTHER -> Unit
    }
    return stringResource(R.string.place_n, p.id.removePrefix("p").toIntOrNull() ?: 0)
}

// ── Building blocks ──────────────────────────────────────────────────────────

@Composable
fun HCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    val shape = RoundedCornerShape(Spacing.cardRadius)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, colors = colors) {
            Column(Modifier.padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s), content = content)
        }
    } else {
        Card(modifier = modifier.fillMaxWidth(), shape = shape, colors = colors) {
            Column(Modifier.padding(Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s), content = content)
        }
    }
}

/** The title in a detail screen's bar: "from → to" with long names takes two smaller lines. */
@Composable
fun BarTitle(text: String) {
    Text(text, style = if (text.length > 24) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** The title of a tab, the same height on all of them, with room for its actions. */
@Composable
fun ScreenTitle(text: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.m).heightIn(min = Spacing.touch), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f).semantics { heading() })
        actions()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { heading() }.padding(top = Spacing.l, bottom = Spacing.s),
    )
}

@Composable
fun ModeBadge(mode: Mode, modifier: Modifier = Modifier, size: Int = 36) {
    val c = Hdyn.modes.of(mode)
    Box(
        modifier.size(size.dp).clip(CircleShape).background(c.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(modeIcon(mode), contentDescription = modeName(mode), tint = c, modifier = Modifier.size((size * 0.6).dp))
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = Spacing.xxl, horizontal = Spacing.l),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touch).clickable { onChange(!checked) }.padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.width(Spacing.m))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** A row that opens a screen; [alert]: the subtitle says something needs the user. */
@Composable
fun NavRow(title: String, subtitle: String, alert: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Spacing.touch).clickable(onClick = onClick).padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(Spacing.m))
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
    }
}

@Composable
fun InfoRow(title: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
