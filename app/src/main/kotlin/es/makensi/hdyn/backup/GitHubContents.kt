package es.makensi.hdyn.backup

import es.makensi.hdyn.net.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLEncoder
import java.util.Base64

/**
 * The GitHub Contents API for one file of bytes in a private repository: what HDYN's encrypted backup needs.
 * Adapted from the `github-sync-backend` skill's GitHubContents (gtd25): typed errors, rate-limit detection,
 * the > 1 MB raw-blob fallback (the API inlines only files ≤ 1 MB; above that `content` is empty and decoding it
 * yields an EMPTY file), SHA-based compare-and-swap. OkHttp instead of HttpURLConnection so tests use
 * MockWebServer through [baseUrl].
 */
class GitHubContents(
    private val http: OkHttpClient,
    private val token: String,
    private val repo: String, // "owner/name"
    private val baseUrl: String = "https://api.github.com",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val b64d = Base64.getMimeDecoder() // GitHub wraps base64 content at 60 columns

    class Reply(val status: Int, val body: ByteArray, val header: (String) -> String?)

    data class RemoteFile(val bytes: ByteArray, val sha: String)

    private suspend fun request(method: String, path: String, body: String? = null, accept: String = "application/vnd.github+json"): Reply {
        val req = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Authorization", "Bearer $token")
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(method, body?.toRequestBody("application/json".toMediaType()))
            .build()
        val reply = try {
            http.newCall(req).await().use { r -> Reply(r.code, r.body?.bytes() ?: ByteArray(0)) { r.header(it) } }
        } catch (e: InterruptedIOException) {
            throw GitHubError.Timeout(e)
        } catch (e: IOException) {
            throw GitHubError.Network(e)
        }
        detectRateLimit(reply)
        return reply
    }

    /** Primary (Remaining: 0), Retry-After, any 429, or a 403 whose body says "rate limit". */
    private fun detectRateLimit(r: Reply) {
        if (r.status != 403 && r.status != 429) return
        r.header("retry-after")?.toLongOrNull()?.let { throw GitHubError.RateLimited(System.currentTimeMillis() + it * 1000) }
        val reset = r.header("x-ratelimit-reset")?.toLongOrNull()
        if (r.header("x-ratelimit-remaining") == "0" && reset != null) throw GitHubError.RateLimited(reset * 1000 + 1000)
        if (r.status == 429 || String(r.body).contains("rate limit", ignoreCase = true)) {
            throw GitHubError.RateLimited(System.currentTimeMillis() + 60_000)
        }
    }

    private fun fail(r: Reply, what: String): Nothing = when {
        r.status == 401 || r.status == 403 -> throw GitHubError.Auth(r.status)
        r.status == 404 -> throw GitHubError.RepoMissing()
        r.status >= 500 -> throw GitHubError.Server(r.status)
        else -> throw GitHubError.Http(r.status, what)
    }

    private fun contentsPath(path: String) =
        "/repos/$repo/contents/" + path.trim('/').split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun parseObject(r: Reply, what: String): JsonObject = try {
        json.parseToJsonElement(String(r.body, Charsets.UTF_8)).jsonObject
    } catch (e: Exception) {
        throw GitHubError.CorruptRemote("$what is not a JSON object")
    }

    /** Private, reachable, and the token may push. */
    suspend fun checkRepo(): RepoCheck = try {
        val r = request("GET", "/repos/$repo")
        when {
            r.status == 401 || r.status == 403 -> RepoCheck.AUTH
            r.status == 404 -> RepoCheck.NOT_FOUND
            r.status !in 200..299 -> RepoCheck.NETWORK
            else -> {
                val info = parseObject(r, "repository")
                val push = info["permissions"]?.jsonObject?.get("push")?.jsonPrimitive?.booleanOrNull
                when {
                    info["private"]?.jsonPrimitive?.booleanOrNull != true -> RepoCheck.PUBLIC
                    push == false -> RepoCheck.READ_ONLY
                    else -> RepoCheck.OK
                }
            }
        }
    } catch (e: GitHubError) {
        if (e is GitHubError.Auth) RepoCheck.AUTH else RepoCheck.NETWORK
    }

    /** null when the file does not exist. */
    suspend fun getFile(path: String): RemoteFile? {
        val r = request("GET", contentsPath(path))
        if (r.status == 404) {
            // A 404 is also what a missing repo / an invisible one answers: tell them apart once.
            val repoCheck = request("GET", "/repos/$repo")
            if (repoCheck.status == 404) throw GitHubError.RepoMissing()
            return null
        }
        if (r.status !in 200..299) fail(r, "GET contents")
        val obj = parseObject(r, "contents")
        val content = obj["content"]?.jsonPrimitive?.contentOrNull
        val sha = obj["sha"]?.jsonPrimitive?.contentOrNull
        if (content == null || sha == null) throw GitHubError.CorruptRemote("missing content or sha")
        val size = obj["size"]?.jsonPrimitive?.longOrNull
        if (size != null && size > MAX_REMOTE_FILE_BYTES) throw GitHubError.CorruptRemote("file is $size bytes, over the limit")
        val encoding = obj["encoding"]?.jsonPrimitive?.contentOrNull
        if (encoding == "none" || (content.isEmpty() && (size ?: 0) > 0)) {
            val raw = request("GET", "/repos/$repo/git/blobs/$sha", accept = "application/vnd.github.raw")
            if (raw.status !in 200..299) fail(raw, "GET blob")
            if (raw.body.size > MAX_REMOTE_FILE_BYTES) throw GitHubError.CorruptRemote("file over the limit")
            return RemoteFile(raw.body, sha)
        }
        val bytes = try { b64d.decode(content) } catch (e: IllegalArgumentException) {
            throw GitHubError.CorruptRemote("content is not base64")
        }
        return RemoteFile(bytes, sha)
    }

    /** Only the sha (for a write on top): no body decoding. null when absent. */
    suspend fun shaOf(path: String): String? {
        val r = request("GET", contentsPath(path))
        if (r.status == 404) return null
        if (r.status !in 200..299) fail(r, "GET contents")
        return parseObject(r, "contents")["sha"]?.jsonPrimitive?.contentOrNull
            ?: throw GitHubError.CorruptRemote("missing sha")
    }

    /** Compare-and-swap write; [sha] = the sha read (null only to create). Returns the new sha. */
    suspend fun putFile(path: String, bytes: ByteArray, sha: String?, message: String): String {
        val body = buildString {
            append("{\"message\":").append(JsonPrimitive(message).toString())
            append(",\"content\":\"").append(Base64.getEncoder().encodeToString(bytes)).append('"')
            if (sha != null) append(",\"sha\":\"").append(sha).append('"')
            append('}')
        }
        val r = request("PUT", contentsPath(path), body)
        if (r.status == 409 || (r.status == 422 && sha == null)) throw GitHubError.Conflict()
        if (r.status !in 200..299) fail(r, "PUT contents")
        return parseObject(r, "PUT reply")["content"]?.jsonObject?.get("sha")?.jsonPrimitive?.contentOrNull
            ?: throw GitHubError.CorruptRemote("no sha in PUT reply")
    }

    /** Deletes [path] at [sha] (a commit); a file already gone is fine. */
    suspend fun deleteFile(path: String, sha: String, message: String) {
        val body = "{\"message\":" + JsonPrimitive(message).toString() + ",\"sha\":\"" + sha + "\"}"
        val r = request("DELETE", contentsPath(path), body)
        if (r.status == 404) return
        if (r.status !in 200..299) fail(r, "DELETE contents")
    }

    companion object {
        const val MAX_REMOTE_FILE_BYTES = 50L * 1024 * 1024
    }
}

enum class RepoCheck { OK, AUTH, NOT_FOUND, PUBLIC, READ_ONLY, NETWORK }

/** Messages never carry the token, the repo's content or a path the user typed beyond what they configured. */
sealed class GitHubError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NoToken : GitHubError("No GitHub token stored")
    class BadRepo(why: String) : GitHubError("Repository not usable: $why")
    class RateLimited(val resetAtMs: Long) : GitHubError("GitHub rate limit; resumes at $resetAtMs")
    class Auth(val status: Int) : GitHubError("Token rejected ($status)")
    class RepoMissing : GitHubError("Repository not found (or the token cannot see it)")
    class WouldLose : GitHubError("Much smaller than the backups there")
    class Conflict : GitHubError("The file changed while writing it")
    class Server(val status: Int) : GitHubError("GitHub unavailable ($status)")
    class Http(val status: Int, what: String) : GitHubError("GitHub API error $status: $what")
    class CorruptRemote(what: String) : GitHubError("Malformed GitHub response: $what")
    class Timeout(cause: Throwable) : GitHubError("Request timed out", cause)
    class Network(cause: Throwable) : GitHubError("No connection", cause)
}
