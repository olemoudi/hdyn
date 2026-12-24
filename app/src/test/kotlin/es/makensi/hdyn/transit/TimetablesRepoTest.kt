package es.makensi.hdyn.transit

import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.demo.Simulator
import es.makensi.hdyn.core.transit.TransitCheck
import es.makensi.hdyn.core.transit.TransitFeed
import es.makensi.hdyn.core.transit.TransitNet
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TimetablesRepoTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val temp get() = File(dir, "timetables")
    private var on = true
    private val answers = HashMap<String, MockResponse>()

    init {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = answers[request.path] ?: MockResponse().setResponseCode(404) }
    }

    private fun repo() = TimetablesRepo(
        File(dir, "transitchecks.json"), temp, OkHttpClient(), { on },
        listOf(
            TransitFeed(TransitNet.METRO, listOf(server.url("/withdrawn").toString(), server.url("/metro").toString()), frequencies = true),
            TransitFeed(TransitNet.EMT, listOf(server.url("/emt").toString())),
        ),
    )

    private val zip = ByteArrayOutputStream().also { b ->
        ZipOutputStream(b).use { z ->
            mapOf(
                "stops.txt" to "stop_id,stop_name,stop_lat,stop_lon\nH,HOME,40.4302,-3.7002\nW,WORK,40.4648,-3.6402\n",
                "calendar.txt" to "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nW,1,1,1,1,1,1,1,20260101,20271231\n",
                "routes.txt" to "route_id,route_short_name\nr,10\n", "trips.txt" to "route_id,service_id,trip_id\nr,W,go\nr,W,back\n",
                "stop_times.txt" to "trip_id,arrival_time,departure_time,stop_id,stop_sequence\ngo,06:00:00,06:00:00,H,1\ngo,06:09:00,06:09:00,W,2\nback,06:00:00,06:00:00,W,1\nback,06:09:00,06:09:00,H,2\n",
                "frequencies.txt" to "trip_id,start_time,end_time,headway_secs\ngo,06:00:00,25:00:00,300\nback,06:00:00,25:00:00,300\n",
            ).forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
        }
    }.toByteArray()
    private fun file() = MockResponse().setBody(Buffer().write(zip))

    private fun TimetablesRepo.go(settle: Boolean = false, at: Long = now, mayGoOn: () -> Boolean = { true }) = runBlocking { run(routes, 1.25, zone, settle, mayGoOn) { at } }

    @AfterEach fun stop() = server.shutdown()

    @Test
    fun `whole files are asked for, nothing about the user, and nothing is left behind`() {
        answers["/withdrawn"] = MockResponse().setBody("<html>gone</html>"); answers["/metro"] = file(); answers["/emt"] = file()
        val r = repo()
        r.go()
        assertTrue(r.flow.value.any { it.status == TransitCheck.Status.OK && it.missing.isEmpty() }, r.lastRun.toString())
        assertFalse(temp.exists())
        assertTrue(r.sizeBytes() < 20_000)
        repeat(server.requestCount) { val q = server.takeRequest(); assertEquals("GET", q.method); assertFalse('?' in q.path!!); assertEquals(0, q.bodySize) }
        // Kept, and not asked again the next day.
        val asked = server.requestCount
        repo().apply { assertEquals(r.flow.value, flow.value) }.go(at = now + 86_400_000)
        assertEquals(asked, server.requestCount)
        runBlocking { r.clear() }
        assertEquals(0, r.sizeBytes())
    }

    @Test
    fun `a network out of reach is tried again, and in the end done without`() {
        answers["/metro"] = file()
        val r = repo()
        r.go()
        assertTrue(r.serverFailed && r.flow.value.isEmpty())
        val asked = server.requestCount
        r.go(settle = true)
        assertEquals(asked + 1, server.requestCount, "the file already here is not fetched twice")
        assertFalse(r.serverFailed)
        assertTrue(r.flow.value.isNotEmpty() && r.flow.value.all { it.missing == setOf(TransitNet.EMT) })
        assertFalse(temp.exists())
    }

    @Test
    fun `unplugged or turned off it asks for nothing`() {
        repo().go { false }
        on = false
        repo().go()
        assertEquals(0, server.requestCount)
    }

    companion object {
        private val zone = ZoneId.of("Europe/Madrid")
        private val k by lazy { Simulator.run(Simulator.generate(LocalDate.of(2026, 3, 2), 21, zone).first, zone).first }
        private val routes: List<Route> by lazy { Routes.of(k, zone) }
        private val now by lazy { k.trips.maxOf { it.end } }
    }
}
