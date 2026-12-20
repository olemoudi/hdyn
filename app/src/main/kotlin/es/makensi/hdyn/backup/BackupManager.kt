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
import es.makensi.hdyn.core.store.BackupSplit
import java.time.ZoneId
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

    private suspend fun seal(p: BackupPayload, passphrase: String): ByteArray = withContext(Dispatchers.Default) { BackupCrypto.seal(p.encode(), passphrase) }

    /** The whole knowledge in one sealed file (saving to a file: no archives to fetch). */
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

    /**
     * [manual]: back up even if nothing changed since the last one. In pieces ([BackupSplit]): each closed
     * year's archive first (only when it changed, and changes at most weekly unless [manual]), then the main
     * file that lists them — so the repository's history grows by the current year, not by everything.
     */
    suspend fun backupNow(manual: Boolean): Result<Unit> = runCatchingCancellable {
        val s = settings.value
        if (s.backupRepo.isBlank()) throw BackupException(BackupProblem.NOT_CONFIGURED)
        if (secrets.githubToken().isNullOrBlank()) throw BackupException(BackupProblem.NO_TOKEN)
        val pass = secrets.backupPassphrase()?.takeIf { it.isNotEmpty() } ?: throw BackupException(BackupProblem.NO_PASSPHRASE)
        knowledge.ensureLoaded()
        val now = System.currentTimeMillis()
        val k = knowledge.value
        val (h, parts, archiveHashes) = withContext(Dispatchers.Default) {
            val parts = BackupSplit.split(k, now, ZoneId.systemDefault())
            Triple(hash(KnowledgeCodec.encode(k)), parts, parts.archives.mapKeys { it.key.toString() }.mapValues { hash(KnowledgeCodec.encode(it.value)) })
        }
        val changedArchives = archiveHashes.filter { (y, ah) -> s.archiveHashes[y] != ah }
        val archivesDue = manual || now - s.lastArchiveUploadAt > ARCHIVE_EVERY_MS
        // A year never uploaded must go now (the main file no longer carries its trips); an edit can wait a week.
        val toUpload = changedArchives.filterKeys { archivesDue || it !in s.archiveHashes }
        if (!manual && h == s.lastBackupHash && toUpload.isEmpty()) { DiagLog.i("Backup", "unchanged: skipped"); return@runCatchingCancellable }
        var archiveBytes = 0
        for (y in toUpload.keys.sorted()) {
            val sealedArchive = seal(BackupPayload(createdAt = now, appVersion = BuildConfig.VERSION_NAME, knowledge = parts.archives.getValue(y.toInt())), pass)
            remote.put(s.backupRepo, archivePath(s.backupPath, y.toInt()), sealedArchive, "HDYN backup archive $y").getOrElse { throw BackupException(problemOf(it), it) }
            archiveBytes += sealedArchive.size
        }
        val main = seal(
            BackupPayload(
                createdAt = now, appVersion = BuildConfig.VERSION_NAME, knowledge = parts.main,
                settings = settings.encode(s.forBackup()), archives = parts.archives.keys.sorted(),
            ),
            pass,
        )
        remote.put(s.backupRepo, s.backupPath, main, "HDYN backup").getOrElse { throw BackupException(problemOf(it), it) }
        settings.update {
            it.copy(
                lastBackupAt = now, lastBackupHash = h, lastBackupError = null,
                archiveHashes = it.archiveHashes + toUpload,
                lastArchiveUploadAt = if (toUpload.isNotEmpty()) now else it.lastArchiveUploadAt,
            )
        }
        DiagLog.i("Backup", "uploaded main ${main.size} B + ${toUpload.size} archives $archiveBytes B (pending ${changedArchives.size - toUpload.size}) manual=$manual")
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
     * none), then replaces the knowledge; the old file is kept aside. Nothing is replaced if any piece fails.
     */
    suspend fun restoreBytes(bytes: ByteArray, passphrase: String, archive: (suspend (Int) -> ByteArray)? = null): Restored {
        val main = open(bytes, passphrase)
        val archives = main.archives.map { y ->
            val fetch = archive ?: throw BackupException(BackupProblem.NOT_FOUND)
            open(fetch(y), passphrase).knowledge
        }
        val payload = main.copy(knowledge = BackupSplit.join(main.knowledge, archives))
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

/** `hdyn/knowledge.hdyn` → `hdyn/knowledge-2025.hdyn`. */
fun archivePath(mainPath: String, year: Int): String {
    val dir = mainPath.substringBeforeLast('/', "")
    val name = mainPath.substringAfterLast('/')
    val base = name.substringBeforeLast('.', name)
    val ext = name.substringAfterLast('.', "")
    val file = if (ext.isEmpty() || ext == name) "$base-$year" else "$base-$year.$ext"
    return if (dir.isEmpty()) file else "$dir/$file"
}

private const val ARCHIVE_EVERY_MS = 7 * 86_400_000L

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
