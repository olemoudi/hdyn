package es.makensi.hdyn.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import es.makensi.hdyn.R
import es.makensi.hdyn.backup.BackupException
import es.makensi.hdyn.backup.BackupProblem
import es.makensi.hdyn.container
import es.makensi.hdyn.core.store.BackupRotation
import es.makensi.hdyn.ui.components.ConfirmDialog
import es.makensi.hdyn.ui.components.HCard
import es.makensi.hdyn.ui.components.SwitchRow
import es.makensi.hdyn.ui.components.shortDate
import es.makensi.hdyn.ui.components.clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** What the user is being asked a passphrase for. */
private enum class Ask { RESTORE_GITHUB, RESTORE_FILE, EXPORT }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupSection() {
    val ctx = LocalContext.current
    val c = ctx.container
    val scope = rememberCoroutineScope()
    val s by c.settings.flow.collectAsState()
    c.secrets.changes.collectAsState().value
    var repo by remember(s.backupRepo) { mutableStateOf(s.backupRepo) }
    var snapshots by remember { mutableStateOf<List<BackupRotation.Snapshot>?>(null) }
    var chosen by remember { mutableStateOf<BackupRotation.Snapshot?>(null) }
    var token by remember { mutableStateOf("") }
    var pass1 by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var pendingFile by remember { mutableStateOf<ByteArray?>(null) }
    var confirmRestore by remember { mutableStateOf<Pair<Ask, String>?>(null) }
    var confirmUndo by remember { mutableStateOf(false) }
    val canUndo = remember(busy) { c.knowledge.canUndoRestore }
    val undone = stringResource(R.string.backup_undone)
    val hasToken = !c.secrets.githubToken().isNullOrBlank()
    val hasPass = !c.secrets.backupPassphrase().isNullOrBlank()

    val problemText = problemTexts()
    fun explain(e: Throwable?): String = (e as? BackupException)?.problem?.let { problemText[it] } ?: problemText.getValue(BackupProblem.NETWORK)
    val doneText = stringResource(R.string.backup_done)
    val validOk = stringResource(R.string.backup_valid_ok)
    val tokenOk = stringResource(R.string.token_valid_ok)
    val tokenBad = stringResource(R.string.token_valid_bad)
    val exportedText = stringResource(R.string.backup_exported)
    val restoredFmt = stringResource(R.string.backup_restored)
    val mismatch = stringResource(R.string.backup_pass_mismatch)
    val savedText = stringResource(R.string.saved)

    var exportBytes by remember { mutableStateOf<ByteArray?>(null) }
    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = exportBytes ?: return@rememberLauncherForActivityResult
        exportBytes = null
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }.isSuccess }
            message = if (ok) exportedText else problemText.getValue(BackupProblem.REFUSED)
        }
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            pendingFile = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull() }
            if (pendingFile != null) ask = Ask.RESTORE_FILE else message = problemText.getValue(BackupProblem.NOT_A_BACKUP)
        }
    }

    HCard {
        Text(stringResource(R.string.backup_intro), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(repo, { repo = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.backup_repo)) }, placeholder = { Text("owner/hdyn-backup") })
        OutlinedTextField(
            token, { token = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(if (hasToken) R.string.token_stored else R.string.token_label)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = { Text(stringResource(R.string.token_help)) },
        )
        OutlinedTextField(
            pass1, { pass1 = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(if (hasPass) R.string.pass_stored else R.string.pass_label)) },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        if (pass1.isNotEmpty()) {
            OutlinedTextField(
                pass2, { pass2 = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.pass_repeat)) },
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Text(stringResource(R.string.pass_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(androidx.compose.ui.unit.Dp(8f))) {
            Button(enabled = !busy, onClick = {
                if (pass1.isNotEmpty() && pass1 != pass2) { message = mismatch; return@Button }
                scope.launch {
                    c.settings.update { it.copy(backupRepo = repo) }
                    if (token.isNotBlank()) { c.secrets.setGithubToken(token); token = "" }
                    if (pass1.isNotEmpty()) { c.secrets.setBackupPassphrase(pass1); pass1 = ""; pass2 = "" }
                    message = savedText
                }
            }) { Text(stringResource(R.string.save)) }
            OutlinedButton(enabled = !busy && repo.isNotBlank(), onClick = {
                busy = true
                scope.launch {
                    // Validate what was just typed: the remote client reads the stored token.
                    if (token.isNotBlank()) { c.secrets.setGithubToken(token); token = "" }
                    val t = c.secrets.githubToken() ?: ""
                    val repoOk = c.validateBackupRepo(repo)
                    // What failed before is fixed: the red line would only mislead until the next backup.
                    if (repoOk.isSuccess && repo == s.backupRepo) c.settings.update { it.copy(lastBackupError = null) }
                    val upd = t.isNotBlank() && runCatching { c.validateUpdatesToken(t) }.getOrDefault(false)
                    message = (if (repoOk.isSuccess) validOk else explain(BackupException(c.backup.problemOf(repoOk.exceptionOrNull()!!)))) + "\n" + (if (upd) tokenOk else tokenBad)
                    busy = false
                }
            }) { Text(stringResource(R.string.check_access)) }
        }
        SwitchRow(stringResource(R.string.backup_auto), stringResource(R.string.backup_auto_sub), s.autoBackup) { v -> scope.launch { c.settings.update { it.copy(autoBackup = v) } } }
        val last = if (s.lastBackupAt > 0) stringResource(R.string.backup_last, shortDate(s.lastBackupAt), clock(s.lastBackupAt)) else stringResource(R.string.backup_never)
        Text(last, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        backupProblemText(s.lastBackupError)?.let { e ->
            Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(androidx.compose.ui.unit.Dp(8f))) {
            OutlinedButton(enabled = !busy && hasPass, onClick = {
                busy = true
                scope.launch {
                    val r = c.backup.backupNow(manual = true)
                    message = if (r.isSuccess) doneText else explain(r.exceptionOrNull())
                    busy = false
                }
            }) { Text(stringResource(R.string.backup_now)) }
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    // Today's, ~1 week and ~1 month old: the user picks. None listed = the old one-file format.
                    c.backup.remoteSnapshots().fold(
                        { list -> if (list.isEmpty()) { chosen = null; ask = Ask.RESTORE_GITHUB } else snapshots = list },
                        { message = explain(it) },
                    )
                    busy = false
                }
            }) { Text(stringResource(R.string.backup_restore_github)) }
            OutlinedButton(enabled = !busy, onClick = { ask = Ask.EXPORT }) { Text(stringResource(R.string.backup_export)) }
            OutlinedButton(enabled = !busy, onClick = { openDoc.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.backup_import)) }
        }
        if (canUndo) OutlinedButton(enabled = !busy, onClick = { confirmUndo = true }) { Text(stringResource(R.string.backup_undo)) }
        message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
    }

    ask?.let { what ->
        PassphraseDialog(
            prefill = if (what == Ask.EXPORT) c.secrets.backupPassphrase().orEmpty() else "",
            onDismiss = { ask = null; pendingFile = null },
            onOk = { pass ->
                ask = null
                if (what == Ask.EXPORT) {
                    busy = true
                    scope.launch {
                        exportBytes = c.backup.sealed(pass)
                        busy = false
                        createDoc.launch("hdyn-${LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)}.hdyn")
                    }
                } else {
                    confirmRestore = what to pass
                }
            },
        )
    }
    snapshots?.let { list ->
        AlertDialog(
            onDismissRequest = { snapshots = null },
            title = { Text(stringResource(R.string.backup_pick_title)) },
            text = {
                androidx.compose.foundation.layout.Column {
                    for (snap in list) {
                        val slot = stringResource(
                            when (snap.slot) {
                                BackupRotation.Slot.DAILY -> R.string.backup_slot_daily
                                BackupRotation.Slot.WEEKLY -> R.string.backup_slot_weekly
                                BackupRotation.Slot.MONTHLY -> R.string.backup_slot_monthly
                            },
                        )
                        val day = snap.date.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
                        TextButton(onClick = { chosen = snap; snapshots = null; ask = Ask.RESTORE_GITHUB }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.backup_pick_item, slot, day) + if (snap.bytes > 0) " · " + fileSize(snap.bytes) else "", modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { snapshots = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmUndo) ConfirmDialog(
        stringResource(R.string.backup_undo), stringResource(R.string.backup_undo_body), stringResource(R.string.backup_undo),
        onConfirm = {
            busy = true
            scope.launch {
                val r = c.scope.async { es.makensi.hdyn.util.runCatchingCancellable { c.knowledge.undoRestore() } }.await()
                message = if (r.isSuccess) undone else problemText.getValue(BackupProblem.NOT_A_BACKUP)
                busy = false
            }
        },
        onDismiss = { confirmUndo = false },
    )
    confirmRestore?.let { (what, pass) ->
        ConfirmDialog(
            stringResource(R.string.backup_restore_title), stringResource(R.string.backup_restore_body), stringResource(R.string.backup_restore_go),
            onConfirm = {
                busy = true
                scope.launch {
                    val file = pendingFile
                    val snapshot = chosen
                    pendingFile = null
                    // In the app's scope: a restore once confirmed goes on although this screen is left.
                    val r = c.scope.async {
                        val done = if (what == Ask.RESTORE_GITHUB) c.backup.restoreFromGitHub(pass, snapshot)
                        else es.makensi.hdyn.util.runCatchingCancellable { c.backup.restoreBytes(file!!, pass) }
                        if (done.isSuccess) c.tracker.reset()
                        done
                    }.await()
                    message = r.fold({ restoredFmt.format(it.trips, it.places) }, { explain(it) })
                    busy = false
                }
            },
            onDismiss = { confirmRestore = null },
        )
    }
}

/** Why the last backup failed, in words; null when it did not. */
@Composable
internal fun backupProblemText(error: String?): String? =
    error?.let { e -> runCatching { BackupProblem.valueOf(e) }.getOrNull()?.let { problemTexts()[it] } ?: e }

@Composable
private fun problemTexts(): Map<BackupProblem, String> = mapOf(
    BackupProblem.NOT_CONFIGURED to stringResource(R.string.bp_not_configured),
    BackupProblem.NO_TOKEN to stringResource(R.string.bp_no_token),
    BackupProblem.NO_PASSPHRASE to stringResource(R.string.bp_no_passphrase),
    BackupProblem.WRONG_PASSPHRASE to stringResource(R.string.bp_wrong_passphrase),
    BackupProblem.NOT_A_BACKUP to stringResource(R.string.bp_not_a_backup),
    BackupProblem.NOT_FOUND to stringResource(R.string.bp_not_found),
    BackupProblem.NETWORK to stringResource(R.string.bp_network),
    BackupProblem.REFUSED to stringResource(R.string.bp_refused),
    BackupProblem.TOKEN_REJECTED to stringResource(R.string.bp_token_rejected),
    BackupProblem.TOKEN_READ_ONLY to stringResource(R.string.bp_token_read_only),
    BackupProblem.REPO_NOT_SEEN to stringResource(R.string.bp_repo_not_seen),
    BackupProblem.MUCH_SMALLER to stringResource(R.string.bp_much_smaller),
)

@Composable
private fun PassphraseDialog(prefill: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var pass by remember { mutableStateOf(prefill) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pass_label)) },
        text = {
            OutlinedTextField(
                pass, { pass = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
        },
        confirmButton = { TextButton(enabled = pass.isNotEmpty(), onClick = { onOk(pass) }) { Text(stringResource(R.string.continue_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
