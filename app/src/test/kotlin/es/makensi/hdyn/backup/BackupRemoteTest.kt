package es.makensi.hdyn.backup

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Base64

class BackupRemoteTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient()

    @BeforeEach fun start() { server = MockWebServer().apply { start() } }
    @AfterEach fun stop() = server.shutdown()

    private fun remote(token: String? = "github_pat_test") = BackupRemote(client, { token }, server.url("").toString())
    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    @Test
    fun `put creates the file when it does not exist`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"content":{"sha":"new1"}}"""))
        val r = remote().put("me/backups", "hdyn/backup.hdyn", byteArrayOf(1, 2, 3), "backup")
        assertTrue(r.isSuccess, r.exceptionOrNull()?.toString())
        assertEquals("/repos/me/backups/contents/hdyn/backup.hdyn", server.takeRequest().path)
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("Bearer github_pat_test", put.getHeader("Authorization"))
        val body = put.body.readUtf8()
        assertTrue(b64(byteArrayOf(1, 2, 3)) in body)
        assertTrue("\"sha\"" !in body)
    }

    @Test
    fun `put replaces the file on top of its current sha`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"sha":"old9","content":"","size":3}"""))
        server.enqueue(MockResponse().setBody("""{"content":{"sha":"new2"}}"""))
        assertTrue(remote().put("me/backups", "b.hdyn", byteArrayOf(9), "backup").isSuccess)
        server.takeRequest()
        assertTrue("\"sha\":\"old9\"" in server.takeRequest().body.readUtf8())
    }

    @Test
    fun `put retries once when the file moved meanwhile`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"sha":"a"}"""))
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody("""{"sha":"b"}"""))
        server.enqueue(MockResponse().setBody("""{"content":{"sha":"c"}}"""))
        assertTrue(remote().put("me/backups", "b.hdyn", byteArrayOf(9), "backup").isSuccess)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `get decodes inline content`() = runBlocking {
        val bytes = ByteArray(300) { it.toByte() }
        // GitHub wraps base64 at 60 columns.
        val wrapped = b64(bytes).chunked(60).joinToString("\\n")
        server.enqueue(MockResponse().setBody("""{"sha":"s","content":"$wrapped","encoding":"base64","size":300}"""))
        assertArrayEquals(bytes, remote().get("me/backups", "b.hdyn").getOrThrow())
    }

    @Test
    fun `get over 1 MB falls back to the raw blob`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"sha":"big","content":"","encoding":"none","size":2000000}"""))
        server.enqueue(MockResponse().setBody("RAW"))
        assertArrayEquals("RAW".toByteArray(), remote().get("me/backups", "b.hdyn").getOrThrow())
        server.takeRequest()
        val blob = server.takeRequest()
        assertEquals("/repos/me/backups/git/blobs/big", blob.path)
        assertEquals("application/vnd.github.raw", blob.getHeader("Accept"))
    }

    @Test
    fun `get answers null for a missing file in an existing repo`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("""{"private":true}"""))
        assertNull(remote().get("me/backups", "b.hdyn").getOrThrow())
    }

    @Test
    fun `get on a missing repo is an error, not an empty backup`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(remote().get("me/backups", "b.hdyn").exceptionOrNull() is GitHubError.RepoMissing)
    }

    @Test
    fun `no token means no network at all`() = runBlocking {
        assertTrue(remote(token = null).put("me/backups", "b", byteArrayOf(1), "m").exceptionOrNull() is GitHubError.NoToken)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a malformed repo name is refused before any request`() = runBlocking {
        assertTrue(remote().validate("not a repo").exceptionOrNull() is GitHubError.BadRepo)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `validate refuses a public repo and a read-only token`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"private":false,"permissions":{"push":true}}"""))
        assertTrue(remote().validate("me/backups").exceptionOrNull() is GitHubError.BadRepo)
        server.enqueue(MockResponse().setBody("""{"private":true,"permissions":{"push":false}}"""))
        assertTrue(remote().validate("me/backups").exceptionOrNull() is GitHubError.Auth)
        server.enqueue(MockResponse().setBody("""{"private":true,"permissions":{"push":true}}"""))
        server.enqueue(MockResponse().setBody("""{"id":1}"""))
        assertTrue(remote().validate("me/backups").isSuccess)
    }

    @Test
    fun `a token that can only read does not pass validation`() = runBlocking {
        // GitHub reports the user's own rights in "permissions": only writing tells (seen on a phone, 0.1.8).
        server.enqueue(MockResponse().setBody("""{"private":true,"permissions":{"push":true}}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Resource not accessible by personal access token"}"""))
        assertEquals(403, (remote().validate("me/backups").exceptionOrNull() as GitHubError.Auth).status)
    }

    @Test
    fun `a rejected token and the rate limit are told apart`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(remote().get("me/backups", "b").exceptionOrNull() is GitHubError.Auth)
        server.enqueue(MockResponse().setResponseCode(403).setHeader("x-ratelimit-remaining", "0").setHeader("x-ratelimit-reset", "2000000000"))
        assertTrue(remote().get("me/backups", "b").exceptionOrNull() is GitHubError.RateLimited)
    }
}
