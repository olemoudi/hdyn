package es.makensi.hdyn.backup

import es.makensi.hdyn.core.store.BackupRotation
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.URLDecoder
import java.time.LocalDate

/** A tiny GitHub: one repository that starts empty, its releases and their assets, in memory. */
private class FakeGitHub : Dispatcher() {
    var hasCommit = false
    var releaseId: Long? = null
    val assets = linkedMapOf<Long, Pair<String, ByteArray>>()
    private var nextId = 100L
    val calls = mutableListOf<String>()

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path!!
        calls += "${request.method} ${path.substringBefore('?')}"
        val r = Regex("""/repos/me/b(/.*)""").matchEntire(path.substringBefore('?'))?.groupValues?.get(1) ?: return MockResponse().setResponseCode(404)
        return when {
            request.method == "GET" && r == "/releases/tags/hdyn-backup" ->
                releaseId?.let { MockResponse().setBody("""{"id":$it}""") } ?: MockResponse().setResponseCode(404)
            request.method == "POST" && r == "/releases" ->
                if (!hasCommit) MockResponse().setResponseCode(422).setBody("""{"message":"Repository is empty."}""")
                else { releaseId = 1; MockResponse().setResponseCode(201).setBody("""{"id":1}""") }
            request.method == "GET" && r == "/contents/README.md" -> MockResponse().setResponseCode(404)
            request.method == "PUT" && r == "/contents/README.md" -> { hasCommit = true; MockResponse().setResponseCode(201).setBody("""{"content":{"sha":"r1"}}""") }
            request.method == "POST" && r == "/releases/1/assets" -> {
                val name = URLDecoder.decode(path.substringAfter("name="), "UTF-8")
                val id = nextId++
                assets[id] = name to request.body.readByteArray()
                MockResponse().setResponseCode(201).setBody("""{"id":$id,"name":"$name"}""")
            }
            request.method == "GET" && r == "/releases/1/assets" ->
                MockResponse().setBody(assets.entries.joinToString(",", "[", "]") { """{"id":${it.key},"name":"${it.value.first}","size":${it.value.second.size}}""" })
            request.method == "PATCH" && r.startsWith("/releases/assets/") -> {
                val id = r.substringAfterLast('/').toLong()
                val name = Regex(""""name":"([^"]+)"""").find(request.body.readUtf8())!!.groupValues[1]
                check(assets.values.none { it.first == name }) { "name taken: $name" }
                assets[id] = name to assets.getValue(id).second
                MockResponse().setBody("""{"id":$id}""")
            }
            request.method == "DELETE" && r.startsWith("/releases/assets/") -> {
                assets.remove(r.substringAfterLast('/').toLong()); MockResponse().setResponseCode(204)
            }
            request.method == "GET" && r.startsWith("/releases/assets/") ->
                MockResponse().setBody(okio.Buffer().write(assets.getValue(r.substringAfterLast('/').toLong()).second))
            else -> MockResponse().setResponseCode(404)
        }
    }
}

class BackupReleasesTest {
    private lateinit var server: MockWebServer
    private val gh = FakeGitHub()

    @BeforeEach fun start() { server = MockWebServer().apply { dispatcher = gh; start() } }
    @AfterEach fun stop() = server.shutdown()

    private fun remote() = BackupRemote(OkHttpClient(), { "github_pat_test" }, server.url("").toString(), server.url("").toString())

    @Test
    fun `an empty repository gets a README, a release, and then three backups at most`() = runBlocking {
        val start = LocalDate.of(2026, 12, 21)
        for (d in 0 until 45) {
            val r = remote().putRotated("me/b", byteArrayOf(d.toByte()), start.plusDays(d.toLong()))
            assertTrue(r.isSuccess, "day $d: ${r.exceptionOrNull()}")
            assertTrue(gh.assets.size <= 3, "day $d: ${gh.assets.values.map { it.first }}")
        }
        assertTrue(gh.hasCommit && gh.releaseId == 1L)
        val names = gh.assets.values.map { it.first }.toSet()
        assertTrue("hdyn-daily-2027-02-03.hdyn" in names, names.toString())
        assertEquals(3, names.size)
        // Today's bytes are today's backup.
        val daily = gh.assets.values.first { it.first.startsWith("hdyn-daily") }
        assertArrayEquals(byteArrayOf(44), daily.second)
    }

    @Test
    fun `the user can list the backups and download one`() = runBlocking {
        val start = LocalDate.of(2026, 12, 21)
        for (d in 0 until 10) remote().putRotated("me/b", byteArrayOf(d.toByte()), start.plusDays(d.toLong()))
        val snaps = remote().snapshots("me/b").getOrThrow()
        // Day 8 (index 7): the first weekly (day 1) turned monthly, day 7's daily turned weekly.
        assertEquals(listOf(BackupRotation.Slot.DAILY, BackupRotation.Slot.WEEKLY, BackupRotation.Slot.MONTHLY), snaps.map { it.slot })
        assertArrayEquals(byteArrayOf(9), remote().download("me/b", snaps[0].id).getOrThrow())
        assertArrayEquals(byteArrayOf(6), remote().download("me/b", snaps[1].id).getOrThrow())
        assertArrayEquals(byteArrayOf(0), remote().download("me/b", snaps[2].id).getOrThrow())
    }

    @Test
    fun `no release yet means no backups, not an error`() = runBlocking {
        assertEquals(emptyList<BackupRotation.Snapshot>(), remote().snapshots("me/b").getOrThrow())
    }

    @Test
    fun `an almost empty phone does not replace good backups by itself`() = runBlocking {
        val start = LocalDate.of(2026, 12, 21)
        val good = ByteArray(50_000)
        for (d in 0 until 10) assertTrue(remote().putRotated("me/b", good, start.plusDays(d.toLong())).isSuccess)
        val before = gh.assets.values.map { it.first }
        val r = remote().putRotated("me/b", ByteArray(2_000), start.plusDays(10))
        assertTrue(r.exceptionOrNull() is GitHubError.WouldLose)
        assertEquals(before, gh.assets.values.map { it.first }, "nothing uploaded, renamed or deleted")
        assertTrue(remote().putRotated("me/b", ByteArray(35_000), start.plusDays(10)).isSuccess, "thinning is no loss")
        val kept = remote().putRotated("me/b", ByteArray(2_000), start.plusDays(11), mayShrink = true).getOrThrow()
        assertEquals(2_000L, kept.first().bytes, "the user asked for it")
    }
}
