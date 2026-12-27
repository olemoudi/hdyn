package es.makensi.hdyn.backup

import es.makensi.hdyn.core.store.BackupRotation
import es.makensi.hdyn.net.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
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

/**
 * The backups as assets of one release ([TAG]) in the user's private repository: unlike files, assets leave no
 * history behind, so keeping three ([BackupRotation]) keeps the repository the size of three backups for good.
 * A release needs a commit to tag: an empty repository gets a README first. Asset downloads redirect to
 * GitHub's storage host; OkHttp drops the Authorization header when the host changes.
 */
class GitHubReleases(
    private val http: OkHttpClient,
    private val token: String,
    private val repo: String,
    private val baseUrl: String = "https://api.github.com",
    private val uploadUrl: String = "https://uploads.github.com",
) {
    private val json = Json { ignoreUnknownKeys = true }

    private class Reply(val status: Int, val body: ByteArray)

    private suspend fun call(method: String, url: String, body: ByteArray? = null, type: String = "application/json", accept: String = "application/vnd.github+json"): Reply {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", accept)
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(method, body?.toRequestBody(type.toMediaType()))
            .build()
        val r = try {
            http.newCall(req).await().use { Reply(it.code, it.body?.bytes() ?: ByteArray(0)) }
        } catch (e: InterruptedIOException) {
            throw GitHubError.Timeout(e)
        } catch (e: IOException) {
            throw GitHubError.Network(e)
        }
        if (r.status == 429 || (r.status == 403 && String(r.body).contains("rate limit", true))) {
            throw GitHubError.RateLimited(System.currentTimeMillis() + 60_000)
        }
        return r
    }

    private fun api(path: String) = baseUrl.trimEnd('/') + path
    private fun ok(r: Reply, what: String): Reply {
        if (r.status in 200..299) return r
        when {
            r.status == 401 || r.status == 403 -> throw GitHubError.Auth(r.status)
            r.status == 404 -> throw GitHubError.RepoMissing()
            r.status >= 500 -> throw GitHubError.Server(r.status)
            else -> throw GitHubError.Http(r.status, what)
        }
    }
    private fun parse(r: Reply, what: String): JsonElement = try {
        json.parseToJsonElement(String(r.body, Charsets.UTF_8))
    } catch (e: Exception) {
        throw GitHubError.CorruptRemote("$what is not JSON")
    }
    private fun idOf(e: JsonElement, what: String): Long =
        e.jsonObject["id"]?.jsonPrimitive?.longOrNull ?: throw GitHubError.CorruptRemote("no id in $what")

    /** The backup release's id, or null when there is none yet. */
    suspend fun findRelease(): Long? {
        val r = call("GET", api("/repos/$repo/releases/tags/$TAG"))
        if (r.status == 404) return null
        return idOf(parse(ok(r, "GET release"), "release"), "release")
    }

    /** The backup release, created when missing (with a README first if the repository is empty). */
    suspend fun ensureRelease(): Long {
        findRelease()?.let { return it }
        val body = """{"tag_name":"$TAG","name":"HDYN backups","body":${JsonPrimitive(RELEASE_NOTE)},"prerelease":true,"make_latest":"false"}"""
        var r = call("POST", api("/repos/$repo/releases"), body.toByteArray())
        if (r.status == 422) {
            // Most likely an empty repository: nothing to tag yet. One small commit, then again.
            GitHubContents(http, token, repo, baseUrl).let { gh ->
                if (gh.shaOf("README.md") == null) gh.putFile("README.md", README.toByteArray(), null, "HDYN backups")
            }
            r = call("POST", api("/repos/$repo/releases"), body.toByteArray())
            if (r.status == 422) findRelease()?.let { return it } // created meanwhile
        }
        return idOf(parse(ok(r, "POST release"), "release"), "release")
    }

    suspend fun assets(releaseId: Long): List<BackupRotation.Asset> {
        val r = ok(call("GET", api("/repos/$repo/releases/$releaseId/assets?per_page=100")), "GET assets")
        return parse(r, "assets").jsonArray.map { a ->
            BackupRotation.Asset(idOf(a, "asset"), a.jsonObject["name"]?.jsonPrimitive?.contentOrNull ?: "", a.jsonObject["size"]?.jsonPrimitive?.longOrNull ?: 0)
        }
    }

    suspend fun upload(releaseId: Long, name: String, bytes: ByteArray): Long {
        val url = uploadUrl.trimEnd('/') + "/repos/$repo/releases/$releaseId/assets?name=" + URLEncoder.encode(name, "UTF-8")
        val r = ok(call("POST", url, bytes, type = "application/octet-stream"), "upload asset")
        return idOf(parse(r, "upload"), "upload")
    }

    suspend fun rename(assetId: Long, name: String) {
        ok(call("PATCH", api("/repos/$repo/releases/assets/$assetId"), """{"name":${JsonPrimitive(name)}}""".toByteArray()), "rename asset")
    }

    suspend fun delete(assetId: Long) {
        val r = call("DELETE", api("/repos/$repo/releases/assets/$assetId"))
        if (r.status != 404) ok(r, "delete asset") // already gone is fine
    }

    suspend fun download(assetId: Long): ByteArray =
        ok(call("GET", api("/repos/$repo/releases/assets/$assetId"), accept = "application/octet-stream"), "download asset").body

    companion object {
        const val TAG = "hdyn-backup"
        private const val RELEASE_NOTE = "Encrypted HDYN backups (today, ~1 week, ~1 month). Managed by the app: do not edit."
        private const val README = "# HDYN backups\n\nEncrypted backups of the HDYN app live in the `hdyn-backup` release. They can only be opened with the passphrase set in the app.\n"
    }
}
