package es.makensi.hdyn.roads

import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.demo.Simulator
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class RoadsRepoTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val tiles get() = File(dir, "roads")
    private var on = true

    private fun repo() = RoadsRepo(File(dir, "mapchecks.json"), tiles, OkHttpClient(), { on }, server.url("/").toString(), pauseMs = 0)
    private fun answer(r: MockResponse) { server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = r } }
    private val empty = MockResponse().setBody("""{"elements":[]}""")

    @AfterEach fun stop() = server.shutdown()

    @Test
    fun `streets are deleted when done and nothing is asked twice`() = runBlocking {
        answer(empty)
        val r = repo()
        assertTrue(r.run(routes, { true }, { now }))
        assertTrue(server.requestCount > 0)
        assertFalse(tiles.exists(), "no streets left behind")
        assertTrue(r.flow.value.isNotEmpty() && r.sizeBytes() < 20_000)
        val asked = server.requestCount
        assertTrue(repo().run(routes, { true }, { now + 86_400_000 }))
        assertEquals(asked, server.requestCount)
        val body = server.takeRequest(1, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue(body.startsWith("data="))
    }

    @Test
    fun `unplugged or turned off it asks for nothing`() = runBlocking {
        answer(empty)
        assertFalse(repo().run(routes, { false }, { now }))
        on = false
        assertTrue(repo().run(routes, { true }, { now }))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a busy server stops the run at once, and an error page is not kept`() = runBlocking {
        answer(MockResponse().setResponseCode(429))
        val r = repo()
        assertFalse(r.run(routes, { true }, { now }))
        assertEquals(1, server.requestCount)
        assertTrue(r.serverFailed)
        answer(MockResponse().setBody("<html>busy</html>"))
        assertFalse(r.run(routes, { true }, { now }))
        assertFalse(tiles.exists())
        assertFalse(r.serverFailed)
        assertTrue(r.flow.value.isEmpty())
    }

    companion object {
        private val zone = ZoneId.of("Europe/Madrid")
        private val k by lazy { Simulator.run(Simulator.generate(LocalDate.of(2026, 3, 2), 21, zone).first, zone).first }
        private val routes: List<Route> by lazy { Routes.of(k, zone) }
        private val now by lazy { k.trips.maxOf { it.end } }
    }
}
