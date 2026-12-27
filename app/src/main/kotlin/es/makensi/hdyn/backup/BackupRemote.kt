package es.makensi.hdyn.backup

import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.util.runCatchingCancellable
import es.makensi.hdyn.core.store.BackupRotation
import okhttp3.OkHttpClient
import java.time.LocalDate

/**
 * The user's encrypted backup file in their own private GitHub repository. The bytes handed in are already
 * encrypted (the passphrase never leaves the phone): this only moves them. Every failure is a typed
 * [GitHubError] inside the Result, so the UI can say whose fault it is (token, repo, network, GitHub).
 */
class BackupRemote(
    private val http: OkHttpClient,
    private val token: () -> String?,
    private val baseUrl: String = "https://api.github.com",
    private val uploadUrl: String = "https://uploads.github.com",
) {
    private fun client(repo: String): GitHubContents {
        val t = token()?.takeIf { it.isNotBlank() } ?: throw GitHubError.NoToken()
        if (!REPO_RE.matches(repo)) throw GitHubError.BadRepo("expected owner/name")
        return GitHubContents(http, t, repo, baseUrl)
    }

    private fun releases(repo: String): GitHubReleases {
        val t = token()?.takeIf { it.isNotBlank() } ?: throw GitHubError.NoToken()
        if (!REPO_RE.matches(repo)) throw GitHubError.BadRepo("expected owner/name")
        return GitHubReleases(http, t, repo, baseUrl, uploadUrl)
    }

    /**
     * Uploads today's backup next to the others and rotates them ([BackupRotation]: today, ~1 week, ~1 month;
     * the rest deleted). The new file goes up under a temporary name first, so a failure halfway never
     * leaves the repository without a backup. Returns the snapshots kept. Unless [mayShrink], much bigger backups are not
     * replaced ([BackupRotation.wouldLose]).
     */
    suspend fun putRotated(repo: String, bytes: ByteArray, today: LocalDate, mayShrink: Boolean = false): Result<List<BackupRotation.Snapshot>> = runCatchingCancellable {
        val gh = releases(repo)
        val release = gh.ensureRelease()
        val before = gh.assets(release)
        if (!mayShrink && BackupRotation.wouldLose(before, bytes.size.toLong())) throw GitHubError.WouldLose()
        val name = BackupRotation.uploadName(System.currentTimeMillis())
        val uploaded = gh.upload(release, name, bytes)
        val assets = before + BackupRotation.Asset(uploaded, name, bytes.size.toLong())
        val ops = BackupRotation.plan(assets, uploaded, today)
        for (op in ops) when (op) {
            is BackupRotation.Op.Delete -> gh.delete(op.id)
            is BackupRotation.Op.Rename -> gh.rename(op.id, op.name)
        }
        val kept = BackupRotation.snapshots(BackupRotation.apply(assets, ops))
        DiagLog.i(TAG, "rotated bytes=${bytes.size} ops=${ops.size} kept=${kept.joinToString(",") { "${it.slot.label}:${it.date}" }}")
        kept
    }.onFailure { DiagLog.w(TAG, "rotated put failed ${it.javaClass.simpleName}: ${it.message}") }

    /** The backups in the release, daily first; empty when there is no release yet. */
    suspend fun snapshots(repo: String): Result<List<BackupRotation.Snapshot>> = runCatchingCancellable {
        val gh = releases(repo)
        val release = gh.findRelease() ?: return@runCatchingCancellable emptyList()
        BackupRotation.snapshots(gh.assets(release))
    }.onFailure { DiagLog.w(TAG, "list failed ${it.javaClass.simpleName}") }

    suspend fun download(repo: String, assetId: Long): Result<ByteArray> = runCatchingCancellable {
        releases(repo).download(assetId).also { DiagLog.i(TAG, "download ok bytes=${it.size}") }
    }.onFailure { DiagLog.w(TAG, "download failed ${it.javaClass.simpleName}") }

    /** Removes files of the old one-file format (0.1.0–0.1.2); missing ones are fine. */
    suspend fun deleteFiles(repo: String, paths: List<String>): Result<Unit> = runCatchingCancellable {
        val gh = client(repo)
        for (p in paths) gh.shaOf(p)?.let { gh.deleteFile(p, it, "HDYN: backups moved to the hdyn-backup release") }
        DiagLog.i(TAG, "old-format files cleaned (${paths.size} checked)")
    }.onFailure { DiagLog.w(TAG, "cleanup failed ${it.javaClass.simpleName}") }

    /** Create or replace [path]: reads the current sha, writes on top; one retry if it moved meanwhile. */
    suspend fun put(repo: String, path: String, bytes: ByteArray, message: String): Result<Unit> = runCatchingCancellable {
        val gh = client(repo)
        try {
            gh.putFile(path, bytes, gh.shaOf(path), message)
        } catch (e: GitHubError.Conflict) {
            gh.putFile(path, bytes, gh.shaOf(path), message)
        }
        DiagLog.i(TAG, "put ok bytes=${bytes.size}")
        Unit
    }.onFailure { DiagLog.w(TAG, "put failed ${it.javaClass.simpleName}: ${it.message}") }

    /** The file's bytes, or null when it does not exist (the repo itself does). */
    suspend fun get(repo: String, path: String): Result<ByteArray?> = runCatchingCancellable {
        client(repo).getFile(path)?.bytes.also { DiagLog.i(TAG, "get ok bytes=${it?.size ?: "absent"}") }
    }.onFailure { DiagLog.w(TAG, "get failed ${it.javaClass.simpleName}: ${it.message}") }

    /** The repository is reachable, private and the token may push to it. */
    suspend fun validate(repo: String): Result<Unit> = runCatchingCancellable {
        when (val c = client(repo).checkRepo().also { DiagLog.i(TAG, "validate: repo $it") }) {
            RepoCheck.OK -> Unit
            RepoCheck.AUTH -> throw GitHubError.Auth(401)
            RepoCheck.NOT_FOUND -> throw GitHubError.RepoMissing()
            RepoCheck.PUBLIC -> throw GitHubError.BadRepo("public repository")
            RepoCheck.READ_ONLY -> throw GitHubError.Auth(403)
            RepoCheck.NETWORK -> throw GitHubError.Network(java.io.IOException("check failed: $c"))
        }
        // "push" is the user's own right, not the token's: a read-only token passes the check above. Making the
        // release the backups live in is the one honest test, and the first backup needs it anyway.
        releases(repo).ensureRelease()
        Unit
    }.onFailure { DiagLog.w(TAG, "validate failed ${it.javaClass.simpleName}: ${it.message}") }

    private companion object {
        const val TAG = "Backup"
        val REPO_RE = Regex("^[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}$")
    }
}
