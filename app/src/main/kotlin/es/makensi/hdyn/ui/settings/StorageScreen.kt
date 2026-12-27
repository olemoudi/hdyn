package es.makensi.hdyn.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.core.store.Retention
import es.makensi.hdyn.data.Leftovers
import es.makensi.hdyn.data.StorageUse
import es.makensi.hdyn.ui.components.ConfirmDialog
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.InfoRow
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.loaded
import es.makensi.hdyn.ui.map.OsmSetup
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "84 kB", as Android's own settings write it. */
@Composable
internal fun fileSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

/** What HDYN takes on the phone and on GitHub, and what of it can go. */
@Composable
fun StorageScreen(onBack: () -> Unit) {
    val c = LocalContext.current.container
    val s by c.settings.flow.collectAsState()
    val k by c.knowledge.flow.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var confirmAside by remember { mutableStateOf(false) }
    val use by loaded("storage", k, tick) { withContext(Dispatchers.IO) { StorageUse.of(c) } }

    SettingsPage(stringResource(R.string.sto_title), onBack) {
        val u = use ?: return@SettingsPage
        SectionTitle(stringResource(R.string.sto_phone))
        HCard {
            Text(fileSize(u.total), style = MaterialTheme.typography.headlineSmall)
            InfoRow(stringResource(R.string.sto_app), fileSize(u.app))
            InfoRow(stringResource(R.string.sto_knowledge), fileSize(u.knowledge))
            InfoRow(stringResource(R.string.steps_title), fileSize(u.steps))
            InfoRow(stringResource(R.string.sto_maps), fileSize(u.maps))
            InfoRow(stringResource(R.string.sto_transport), fileSize(u.transport))
            InfoRow(stringResource(R.string.sto_log), fileSize(u.log))
            if (u.aside > 0) InfoRow(stringResource(R.string.sto_aside), fileSize(u.aside))
            InfoRow(stringResource(R.string.sto_rest), fileSize(u.rest))
            if (u.maps > 0) OutlinedButton(onClick = {
                c.edit("map images deleted") { withContext(Dispatchers.IO) { OsmSetup.clearCache(app) }; tick++ }
            }) { Text(stringResource(R.string.sto_maps_delete)) }
            if (u.aside > 0) OutlinedButton(onClick = { confirmAside = true }) { Text(stringResource(R.string.sto_aside_delete)) }
        }

        SectionTitle(stringResource(R.string.sto_learnt))
        HCard {
            Text(pluralStringResource(R.plurals.sto_trips, k.trips.size, k.trips.size) + ", " + pluralStringResource(R.plurals.sto_places, k.places.size, k.places.size), style = MaterialTheme.typography.bodyLarge)
            Retention.bytesPerYear(k, u.knowledge)?.let {
                Text(stringResource(R.string.sto_per_year, fileSize(it)), style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                stringResource(R.string.sto_learnt_help, Retention.FINE_DAYS, Retention.TRACKLESS_YEARS_BACK),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionTitle(stringResource(R.string.set_backup))
        HCard {
            when {
                s.lastBackupAt == 0L -> Text(stringResource(R.string.backup_never), style = MaterialTheme.typography.bodyMedium)
                s.lastBackupBytes == 0L -> Text(stringResource(R.string.sto_backup_unknown), style = MaterialTheme.typography.bodyMedium)
                else -> {
                    InfoRow(stringResource(R.string.sto_backup_last), fileSize(s.lastBackupBytes))
                    InfoRow(pluralStringResource(R.plurals.sto_backup_all, s.remoteCopies, s.remoteCopies), fileSize(s.remoteBytes))
                }
            }
            Text(stringResource(R.string.sto_backup_help), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
        }
    }

    if (confirmAside) ConfirmDialog(
        stringResource(R.string.sto_aside_delete), stringResource(R.string.sto_aside_body), stringResource(R.string.sto_aside_delete),
        onConfirm = { c.edit("copies set aside deleted") { withContext(Dispatchers.IO) { Leftovers.aside(app.filesDir).forEach { it.delete() } }; tick++ } },
        onDismiss = { confirmAside = false },
    )
}
