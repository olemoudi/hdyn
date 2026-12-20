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
import es.makensi.hdyn.core.store.BackupPayload
import es.makensi.hdyn.core.store.KnowledgeCodec
import es.makensi.hdyn.data.KnowledgeRepo
import es.makensi.hdyn.data.SecretsStore
import es.makensi.hdyn.data.SettingsStore
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Why a backup or restore did not happen, in words the UI can show. */
enum class BackupProblem { NOT_CONFIGURED, NO_TOKEN, NO_PASSPHRASE, WRONG_PASSPHRASE, NOT_A_BACKUP, NOT_FOUND, NETWORK, REFUSED }

class BackupException(val problem: BackupProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/**
 * The encrypted copy of what HDYN learnt, in the user's own private GitHub repository: one file,
 * sealed on the phone with a passphrase only the user knows (PBKDF2 600k + AES-256-GCM, see
 * [BackupCrypto]). GitHub sees ciphertext and nothing else. Daily when something changed.
 */
class BackupManager(
    private val knowledge: KnowledgeRepo,
    private val settings: SettingsStore,
    private val secrets: SecretsStore,
    private val remote: BackupRemote,
) {
    data class Restored(val trips: Int, val places: Int, val createdAt: Long)

    private fun problemOf(e: Throwable) = if (e is GitHubError.Network) BackupProblem.NETWORK else BackupProblem.REFUSED

    private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }.take(16)

    /** The sealed file, ready to upload or save. */
    suspend fun sealed(passphrase: String): ByteArray = withContext(Dispatchers.Default) {
        knowledge.ensureLoaded()
        val payload = BackupPayload(
            createdAt = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            knowledge = knowledge.value,
            settings = settings.encode(settings.value.forBackup()),
        )
        BackupCrypto.seal(payload.encode(), passphrase)
    }

    /** [manual]: back up even if nothing changed since the last one. */
    suspend fun backupNow(manual: Boolean): Result<Unit> = runCatchingCancellable {
        val s = settings.value
        if (s.backupRepo.isBlank()) throw BackupException(BackupProblem.NOT_CONFIGURED)
        if (secrets.githubToken().isNullOrBlank()) throw BackupException(BackupProblem.NO_TOKEN)
        val pass = secrets.backupPassphrase()?.takeIf { it.isNotEmpty() } ?: throw BackupException(BackupProblem.NO_PASSPHRASE)
        knowledge.ensureLoaded()
        val h = withContext(Dispatchers.Default) { hash(KnowledgeCodec.encode(knowledge.value)) }
        if (!manual && h == s.lastBackupHash) { DiagLog.i("Backup", "unchanged: skipped"); return@runCatchingCancellable }
        val bytes = sealed(pass)
        remote.put(s.backupRepo, s.backupPath, bytes, "HDYN backup").getOrElse { throw BackupException(problemOf(it), it) }
        settings.update { it.copy(lastBackupAt = System.currentTimeMillis(), lastBackupHash = h, lastBackupError = null) }
        DiagLog.i("Backup", "uploaded ${bytes.size} B manual=$manual")
    }.onFailure { e ->
        val problem = (e as? BackupException)?.problem ?: BackupProblem.NETWORK
        DiagLog.w("Backup", "failed: $problem ${e.cause?.javaClass?.simpleName ?: ""}")
        settings.update { it.copy(lastBackupError = problem.name) }
    }

    suspend fun restoreFromGitHub(passphrase: String): Result<Restored> = runCatchingCancellable {
        val s = settings.value
        if (s.backupRepo.isBlank()) throw BackupException(BackupProblem.NOT_CONFIGURED)
        if (secrets.githubToken().isNullOrBlank()) throw BackupException(BackupProblem.NO_TOKEN)
        val bytes = remote.get(s.backupRepo, s.backupPath).getOrElse { throw BackupException(problemOf(it), it) }
            ?: throw BackupException(BackupProblem.NOT_FOUND)
        restoreBytes(bytes, passphrase)
    }

    /** Opens a backup (from GitHub or a file), then replaces the knowledge; the old file is kept aside. */
    suspend fun restoreBytes(bytes: ByteArray, passphrase: String): Restored {
        val payload = withContext(Dispatchers.Default) {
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
        knowledge.replace(payload.knowledge)
        payload.settings?.let { e ->
            runCatching { settings.decode(e) }.getOrNull()?.let { restored ->
                // Keep this phone's own bookkeeping and the backup target it already uses.
                settings.update { cur -> restored.copy(trackingPaused = cur.trackingPaused, backupRepo = cur.backupRepo.ifBlank { restored.backupRepo }, introDone = cur.introDone, lastBackupAt = cur.lastBackupAt, lastBackupHash = "", lastBackupError = null) }
            }
        }
        DiagLog.i("Backup", "restored trips=${payload.knowledge.trips.size} places=${payload.knowledge.places.size}")
        return Restored(payload.knowledge.trips.size, payload.knowledge.places.size, payload.createdAt)
    }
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
