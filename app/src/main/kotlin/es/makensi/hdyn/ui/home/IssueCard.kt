package es.makensi.hdyn.ui.home

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import es.makensi.hdyn.R
import es.makensi.hdyn.container
import es.makensi.hdyn.data.StorageProblems
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.diag.Issue
import es.makensi.hdyn.ui.Detail
import es.makensi.hdyn.ui.Nav
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.clock
import es.makensi.hdyn.ui.components.shortDate
import es.makensi.hdyn.ui.settings.backupProblemText
import es.makensi.hdyn.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The one thing that most keeps HDYN from working and the user can fix ([Issue]); nothing when all is well. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IssueCard(nav: Nav) {
    val ctx = LocalContext.current
    val c = ctx.container
    val s by c.settings.flow.collectAsState()
    val gap by c.gap.collectAsState()
    val full by StorageProblems.fullAtMs.collectAsState()
    val k by c.knowledge.flow.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var signals by remember { mutableStateOf<Issue.Signals?>(null) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    LaunchedEffect(tick, gap, full, k, s.trackingPaused, s.lastBackupError, s.lastBackupAt) { signals = withContext(Dispatchers.IO) { Issue.read(c) } }
    val issue = signals?.let { Issue.first(it, s.hiddenIssues, System.currentTimeMillis()) } ?: return
    LaunchedEffect(issue) { DiagLog.i("Issue", "shown: $issue") }

    // Android opens the unused-apps screen only for a result.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }
    fun open(i: Intent) { runCatching { launcher.launch(i) }.onFailure { DiagLog.w("Issue", "no screen for $issue: ${it.javaClass.simpleName}") } }
    val appSettings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
    val (title, body, action) = when (issue) {
        Issue.UNREADABLE -> Triple(stringResource(R.string.iss_unreadable), stringResource(R.string.iss_unreadable_body), R.string.iss_open_backup)
        Issue.STORAGE_FULL -> Triple(stringResource(R.string.iss_full), stringResource(R.string.iss_full_body), R.string.iss_open_storage)
        Issue.RESTRICTED -> Triple(stringResource(R.string.iss_restricted), stringResource(R.string.iss_restricted_body), R.string.iss_open_app)
        Issue.BACKUP -> Triple(stringResource(R.string.iss_backup), backupProblemText(s.lastBackupError).orEmpty(), R.string.iss_open_backup)
        Issue.UNUSED -> Triple(stringResource(R.string.iss_unused), stringResource(R.string.iss_unused_body), R.string.iss_open_app)
        Issue.GAP -> gap.let { g ->
            val (from, to) = g ?: return
            Triple(stringResource(R.string.iss_gap), stringResource(R.string.iss_gap_body, shortDate(from), clock(from), shortDate(to), clock(to)), R.string.iss_open_app)
        }
    }
    HCard {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            OutlinedButton(onClick = {
                when (issue) {
                    Issue.UNREADABLE, Issue.BACKUP -> nav.open(Detail.Backup)
                    Issue.STORAGE_FULL -> open(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
                    Issue.UNUSED -> open(IntentCompat.createManageUnusedAppRestrictionsIntent(ctx, ctx.packageName))
                    Issue.RESTRICTED, Issue.GAP -> open(appSettings)
                }
            }) { Text(stringResource(action)) }
            // The rest go when they are fixed; these two are the user's call.
            if (issue == Issue.GAP) TextButton(onClick = { c.gap.value = null }) { Text(stringResource(R.string.iss_hide)) }
            if (issue == Issue.UNUSED) TextButton(onClick = { c.edit("issue hidden") { settings.update { it.copy(hiddenIssues = it.hiddenIssues + issue.name) } } }) { Text(stringResource(R.string.iss_hide)) }
        }
    }
}
