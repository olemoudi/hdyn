package es.makensi.hdyn.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import es.makensi.hdyn.BuildConfig
import es.makensi.hdyn.container
import es.makensi.hdyn.core.crypto.BackupCrypto
import es.makensi.hdyn.core.crypto.NotABackupException
import es.makensi.hdyn.core.crypto.WrongPassphraseException
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.store.BackupPayload
import es.makensi.hdyn.core.store.BackupRotation
import es.makensi.hdyn.core.store.BackupSplit
import java.time.LocalDate
import es.makensi.hdyn.data.KnowledgeRepo
import es.makensi.hdyn.data.SecretsStore
import es.makensi.hdyn.data.SettingsStore
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Why a backup or restore did not happen, in words the UI can show. */
enum class BackupProblem { NOT_CONFIGURED, NO_TOKEN, NO_PASSPHRASE, WRONG_PASSPHRASE, NOT_A_BACKUP, NOT_FOUND, NETWORK, REFUSED, TOKEN_REJECTED, TOKEN_READ_ONLY, REPO_NOT_SEEN, MUCH_SMALLER }

class BackupException(val problem: BackupProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/**
 * The encrypted copy of what HDYN learnt, in the user's own private GitHub repository: one file,
 * sealed on the phone with a passphrase only the user knows (PBKDF2 600k + AES-256-GCM, see
 * [BackupCrypto]). GitHub sees ciphertext and nothing else. Daily when something changed; today's,
 * ~1 week old and ~1 month old are kept as release assets ([BackupRotation]).
 */
class BackupManager(
    private val knowledge: KnowledgeRepo,
    private val settings: SettingsStore,
    private val secrets: SecretsStore,
    private val remote: BackupRemote,
    private val steps: es.makensi.hdyn.data.StepsStore,
    private val onRestored: suspend () -> Unit = {},
) {
    data class Restored(val trips: Int, val places: Int, val createdAt: Long)

    /** GitHub's answer as something the user can fix: 401 = the token itself, 403 = it lacks a permission. */
    fun problemOf(e: Throwable): BackupProblem = when (e) {
        is GitHubError.Network, is GitHubError.Timeout, is GitHubError.Server, is GitHubError.RateLimited -> BackupProblem.NETWORK
        is GitHubError.Auth -> if (e.status == 401) BackupProblem.TOKEN_REJECTED else BackupProblem.TOKEN_READ_ONLY
        is GitHubError.RepoMissing -> BackupProblem.REPO_NOT_SEEN
        is GitHubError.WouldLose -> BackupProblem.MUCH_SMALLER
        else -> BackupProblem.REFUSED
    }

    private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }.take(16)

    private suspend fun payload(): BackupPayload {
        knowledge.ensureLoaded()
        return BackupPayload(
            createdAt = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            knowledge = knowledge.value,
            settings = settings.encode(settings.value.forBackup()),
            steps = steps.forBackup(),
        )
    }

    /** The whole knowledge in one sealed file (saving to a file: no archives to fetch). */
    suspend fun sealed(passphrase: String): ByteArray = withContext(Dispatchers.Default) { BackupCrypto.seal(payload().encode(), passphrase) }

    /**
     * [manual]: back up even if nothing changed since the last one, or if what is there is much bigger. The whole knowledge in one sealed file, kept
     * as a release asset with ~1-week and ~1-month older ones and nothing else ([BackupRotation]), so the
     * repository never grows. The first time, the file of the old format (0.1.0–0.1.2) is removed.
     */
    suspend fun backupNow(manual: Boolean): Result<Unit> = runCatchingCancellable {
        val s = settings.value
        if (s.backupRepo.isBlank()) throw BackupException(BackupProblem.NOT_CONFIGURED)
        if (secrets.githubToken().isNullOrBlank()) throw BackupException(BackupProblem.NO_TOKEN)
        val pass = secrets.backupPassphrase()?.takeIf { it.isNotEmpty() } ?: throw BackupException(BackupProblem.NO_PASSPHRASE)
        // Everything it carries counts as a change: settings and steps too, not only trips (until 0.1.11).
        val payload = payload()
        val h = withContext(Dispatchers.Default) { hash(payload.copy(createdAt = 0, appVersion = "").encode()) }
        if (!manual && h == s.lastBackupHash) { DiagLog.i("Backup", "unchanged: skipped"); return@runCatchingCancellable }
        val bytes = withContext(Dispatchers.Default) { BackupCrypto.seal(payload.encode(), pass) }
        val kept = remote.putRotated(s.backupRepo, bytes, LocalDate.now(), mayShrink = manual).getOrElse { throw BackupException(problemOf(it), it) }
        val cleaned = s.oldFormatCleaned || remote.deleteFiles(
            s.backupRepo, listOf(s.backupPath) + s.archiveHashes.keys.mapNotNull { it.toIntOrNull()?.let { y -> archivePath(s.backupPath, y) } },
        ).isSuccess
        settings.update { it.copy(lastBackupAt = System.currentTimeMillis(), lastBackupHash = h, lastBackupError = null, lastBackupBytes = bytes.size.toLong(), remoteBytes = kept.sumOf { b -> b.bytes }, remoteCopies = kept.size, oldFormatCleaned = cleaned) }
        DiagLog.i("Backup", "uploaded ${bytes.size} B manual=$manual")
    }.onFailure { e ->
        val problem = (e as? BackupException)?.problem ?: BackupProblem.NETWORK
        DiagLog.w("Backup", "failed: $problem ${e.cause?.javaClass?.simpleName ?: ""}")
        settings.update { it.copy(lastBackupError = problem.name) }
    }

    /** The backups kept on GitHub (daily, weekly, monthly), for the user to pick one to restore. */
    suspend fun remoteSnapshots(): Result<List<BackupRotation.Snapshot>> = runCatchingCancellable {
        val s = settings.value
        if (s.backupRepo.isBlank()) throw BackupException(BackupProblem.NOT_CONFIGURED)
        if (secrets.githubToken().isNullOrBlank()) throw BackupException(BackupProblem.NO_TOKEN)
        remote.snapshots(s.backupRepo).getOrElse { throw BackupException(problemOf(it), it) }
    }

    /**
     * Restores [snapshot] (one of [remoteSnapshots]); null = the old one-file format (0.1.0–0.1.2), a main file
     * at the configured path plus any yearly archives it lists.
     */
    suspend fun restoreFromGitHub(passphrase: String, snapshot: BackupRotation.Snapshot?): Result<Restored> = runCatchingCancellable {
        val s = settings.value
        if (s.backupRepo.isBlank()) throw BackupException(BackupProblem.NOT_CONFIGURED)
        if (secrets.githubToken().isNullOrBlank()) throw BackupException(BackupProblem.NO_TOKEN)
        if (snapshot != null) {
            val bytes = remote.download(s.backupRepo, snapshot.id).getOrElse { throw BackupException(problemOf(it), it) }
            return@runCatchingCancellable restoreBytes(bytes, passphrase)
        }
        val bytes = remote.get(s.backupRepo, s.backupPath).getOrElse { throw BackupException(problemOf(it), it) }
            ?: throw BackupException(BackupProblem.NOT_FOUND)
        restoreBytes(bytes, passphrase) { year ->
            remote.get(s.backupRepo, archivePath(s.backupPath, year)).getOrElse { throw BackupException(problemOf(it), it) }
                ?: throw BackupException(BackupProblem.NOT_FOUND)
        }
    }

    private suspend fun open(bytes: ByteArray, passphrase: String): BackupPayload = withContext(Dispatchers.Default) {
        try {
            BackupPayload.decode(BackupCrypto.open(bytes, passphrase))
        } catch (e: WrongPassphraseException) {
            throw BackupException(BackupProblem.WRONG_PASSPHRASE, e)
        } catch (e: NotABackupException) {
            throw BackupException(BackupProblem.NOT_A_BACKUP, e)
        } catch (e: IllegalArgumentException) {
            throw BackupException(BackupProblem.NOT_A_BACKUP, e)
        }
    }

    /**
     * Opens a backup (from GitHub or a file) and its yearly archives ([archive] fetches one; a file backup has
     * none), then replaces the knowledge, keeping trips this phone made after it ([KnowledgeOps.restore]); the old
     * file is kept aside. Nothing is replaced if any piece fails.
     */
    suspend fun restoreBytes(bytes: ByteArray, passphrase: String, archive: (suspend (Int) -> ByteArray)? = null): Restored {
        val main = open(bytes, passphrase)
        val archives = main.archives.map { y ->
            val fetch = archive ?: throw BackupException(BackupProblem.NOT_FOUND)
            open(fetch(y), passphrase).knowledge
        }
        val payload = main.copy(knowledge = BackupSplit.join(main.knowledge, archives))
        // From here to the end whatever happens to the screen that asked: half a restore is a loss.
        return withContext(NonCancellable) {
            knowledge.replace { KnowledgeOps.restore(payload.knowledge, it, java.time.ZoneId.systemDefault()) }
            steps.restore(payload.steps)
            payload.settings?.let { e ->
                runCatching { settings.decode(e) }.getOrNull()?.let { restored ->
                    // Keep this phone's own bookkeeping and the backup target it already uses.
                    settings.update { cur -> restored.copy(trackingPaused = cur.trackingPaused, backupRepo = cur.backupRepo.ifBlank { restored.backupRepo }, introDone = cur.introDone, hiddenIssues = cur.hiddenIssues, lastBackupAt = cur.lastBackupAt, lastBackupHash = "", lastBackupError = null, lastBackupBytes = cur.lastBackupBytes, remoteBytes = cur.remoteBytes, remoteCopies = cur.remoteCopies) }
                }
            }
            val now = knowledge.value
            DiagLog.i("Backup", "restored trips=${payload.knowledge.trips.size} places=${payload.knowledge.places.size} steps days=${payload.steps.size}; kept from this phone: ${now.trips.size - payload.knowledge.trips.size} trips")
            onRestored()
            Restored(now.trips.size, now.places.size, payload.createdAt)
        }
    }
}

/** `hdyn/knowledge.hdyn` → `hdyn/knowledge-2025.hdyn`. */
fun archivePath(mainPath: String, year: Int): String {
    val dir = mainPath.substringBeforeLast('/', "")
    val name = mainPath.substringAfterLast('/')
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "")
    val file = if (ext.isEmpty() || ext == name) "$base-$year" else "$base-$year.$ext"
    return if (dir.isEmpty()) file else "$dir/$file"
}

class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        if (!c.settings.value.autoBackup || c.settings.value.backupRepo.isBlank()) return Result.success()
        val r = c.backup.backupNow(manual = false)
        val p = (r.exceptionOrNull() as? BackupException)?.problem
        return if (r.isFailure && (p == null || p == BackupProblem.NETWORK)) Result.retry() else Result.success()
    }

    companion object {
        const val NAME = "backup-daily"
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<BackupWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
