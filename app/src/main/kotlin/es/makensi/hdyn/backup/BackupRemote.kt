package es.makensi.hdyn.backup

import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.util.runCatchingCancellable
import okhttp3.OkHttpClient

/**
 * The user's encrypted backup file in their own private GitHub repository. The bytes handed in are already
 * encrypted (the passphrase never leaves the phone): this only moves them. Every failure is a typed
 * [GitHubError] inside the Result, so the UI can say whose fault it is (token, repo, network, GitHub).
 */
class BackupRemote(
    private val http: OkHttpClient,
    private val token: () -> String?,
    private val baseUrl: String = "https://api.github.com",
) {
    private fun client(repo: String): GitHubContents {
        val t = token()?.takeIf { it.isNotBlank() } ?: throw GitHubError.NoToken()
        if (!REPO_RE.matches(repo)) throw GitHubError.BadRepo("expected owner/name")
        return GitHubContents(http, t, repo, baseUrl)
    }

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
        when (val c = client(repo).checkRepo()) {
            RepoCheck.OK -> Unit
            RepoCheck.AUTH -> throw GitHubError.Auth(401)
            RepoCheck.NOT_FOUND -> throw GitHubError.RepoMissing()
            RepoCheck.PUBLIC -> throw GitHubError.BadRepo("public repository")
            RepoCheck.READ_ONLY -> throw GitHubError.BadRepo("token cannot write")
            RepoCheck.NETWORK -> throw GitHubError.Network(java.io.IOException("check failed: $c"))
        }
    }.onFailure { DiagLog.w(TAG, "validate failed ${it.javaClass.simpleName}") }

    private companion object {
        const val TAG = "Backup"
        val REPO_RE = Regex("^[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}$")
    }
}
