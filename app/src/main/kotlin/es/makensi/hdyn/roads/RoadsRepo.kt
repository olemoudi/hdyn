package es.makensi.hdyn.roads

import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import es.makensi.hdyn.container
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.roads.MapCheck
import es.makensi.hdyn.core.roads.MapChecks
import es.makensi.hdyn.core.roads.RoadGraph
import es.makensi.hdyn.core.roads.RoadTile
import es.makensi.hdyn.data.writeTextDurably
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.net.await
import es.makensi.hdyn.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * What the map says about the user's routes, with their consent (Settings → compare with the map).
 *
 * Privacy: only the corners of grid tiles are asked of OpenStreetMap (Overpass), in random order; the ways are
 * worked out here. Battery: runs from [RoadsWorker], only charging and on unmetered Wi-Fi. Storage: streets are
 * temporary (cache dir, capped) and deleted when the work is done; only the answers stay (a few KB).
 */
class RoadsRepo(
    private val file: File,
    private val tilesDir: File,
    http: OkHttpClient,
    private val enabled: () -> Boolean,
    private val endpoint: String = es.makensi.hdyn.transit.StopsRepo.ENDPOINT,
    private val pauseMs: Long = 3_000,
) {
    /** A busy Overpass may think for a minute before it answers. */
    private val http = http.newBuilder().readTimeout(75, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(MapCheck.serializer())
    private val mutex = Mutex()
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<List<MapCheck>> = _flow

    /** For diagnostics: when it last ran and how that ended. */
    @Volatile var lastRun: Pair<Long, String>? = null
        private set

    /** The last run stopped because the server was busy or out of reach: worth another try soon. */
    @Volatile var serverFailed = false
        private set

    private fun load(): List<MapCheck> = runCatching { if (file.exists()) json.decodeFromString(list, file.readText()) else emptyList() }
        .getOrElse { DiagLog.w("Roads", "answers unreadable: ${it.javaClass.simpleName}"); emptyList() }

    fun sizeBytes(): Long = file.length() + tilesBytes()
    private fun tilesBytes(): Long = tilesDir.listFiles()?.sumOf { it.length() } ?: 0L

    /** Looks up the routes that are due. True when nothing is left to do. */
    suspend fun run(routes: List<Route>, mayGoOn: () -> Boolean, now: () -> Long = System::currentTimeMillis): Boolean = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!enabled()) return@withContext true
            val due = MapChecks.due(routes, _flow.value, now())
            serverFailed = false
            // Streets of a run that never got finished do not stay for good.
            tilesDir.listFiles()?.forEach { if (now() - it.lastModified() > STALE_TILE_MS) it.delete() }
            var done = 0
            var why = "done"
            var downloads = 0
            try {
                for (job in due) {
                    if (!enabled() || !mayGoOn()) { why = "stopped"; break }
                    val tiles = job.tiles
                    var graph: RoadGraph? = null
                    if (tiles != null) {
                        val missing = missingOf(tiles)
                        if (tilesBytes() > MAX_TILES_BYTES) { tilesDir.deleteRecursively(); why = "space cap"; break }
                        if (downloads > 0 && downloads + missing.size > MAX_DOWNLOADS) { why = "download cap"; break }
                        for (t in missing) {
                            if (!enabled() || !mayGoOn()) { why = "stopped"; break }
                            if (downloads++ > 0) delay(pauseMs)
                            download(t)
                        }
                        if (why == "stopped") break
                        graph = RoadGraph.build(job.variant.mode, tiles.asSequence().map { GZIPInputStream(tileFile(it).inputStream().buffered()) })
                    }
                    val started = System.currentTimeMillis()
                    val c = MapChecks.check(job, graph, now())
                    if (!enabled()) { why = "turned off"; break }
                    save(MapChecks.keep(listOf(c) + _flow.value, routes.map { it.key }.toSet()))
                    done++
                    DiagLog.i("Roads", "checked mode=${job.variant.mode} status=${c.status} tiles=${tiles?.size} edges=${graph?.edgeCount} own=${c.ownM}m/${c.ownModelS}s real=${c.ownRealS}s fastest=${c.fastest?.modelS}s shortest=${c.shortest?.meters}m in ${System.currentTimeMillis() - started} ms")
                }
            } catch (e: IOException) {
                serverFailed = true; why = "network: ${e.message?.take(40)}"
            } catch (e: OutOfMemoryError) {
                why = "out of memory"
            } catch (e: IllegalArgumentException) {
                // A tile cut short or not JSON (SerializationException is one): fetch them again another day.
                tilesDir.deleteRecursively(); why = "bad tile: ${e.javaClass.simpleName}"
            }
            // Streets stay only while there is work half done.
            if (done == due.size || !enabled()) tilesDir.deleteRecursively()
            if (due.isNotEmpty()) DiagLog.i("Roads", "run: $done of ${due.size} routes, $downloads tiles downloaded, $why, kept ${sizeBytes() / 1024} KB")
            lastRun = now() to "$done/${due.size} $why"
            done == due.size
        }
    }

    /** In random order: the sequence of requests says nothing about direction or ends. */
    private fun missingOf(tiles: Set<RoadTile>): List<RoadTile> = tiles.filterNot { tileFile(it).exists() }.shuffled()

    private fun tileFile(t: RoadTile) = File(tilesDir, "${t.key}.gz")

    private suspend fun download(t: RoadTile) {
        val req = Request.Builder().url(endpoint).post(FormBody.Builder().add("data", t.query()).build()).build()
        http.newCall(req).await().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            tilesDir.mkdirs()
            val part = File(tilesDir, "${t.key}.part")
            try {
                GZIPOutputStream(part.outputStream()).use { out -> r.body!!.byteStream().use { it.copyTo(out) } }
                if (!part.renameTo(tileFile(t))) throw IOException("rename")
            } finally {
                part.delete()
            }
        }
    }

    private fun save(checks: List<MapCheck>) {
        writeTextDurably(file, json.encodeToString(list, checks))
        _flow.value = checks
    }

    /** Turned off: nothing of it stays on the phone. */
    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) { tilesDir.deleteRecursively(); file.delete(); _flow.value = emptyList() }
    }

    companion object {
        const val MAX_TILES_BYTES = 40L * 1024 * 1024
        const val MAX_DOWNLOADS = 40
        const val STALE_TILE_MS = 7 * 86_400_000L
    }
}

/** Once a day at most, and only charging, on unmetered Wi-Fi: it costs the battery nothing. */
class RoadsWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        if (!c.settings.value.compareWithMap) return Result.success()
        c.knowledge.ensureLoaded()
        val power = applicationContext.getSystemService(BatteryManager::class.java)
        val net = applicationContext.getSystemService(ConnectivityManager::class.java)
        val started = System.currentTimeMillis()
        val r = runCatchingCancellable {
            c.roads.run(c.routesNow(), mayGoOn = { power.isCharging && !net.isActiveNetworkMetered && System.currentTimeMillis() - started < MAX_RUN_MS })
        }.onFailure { DiagLog.e("Roads", "run failed", it) }
        // A busy server is tried again with growing pauses (10, 20, 40… min) while the phone goes on charging; tiles
        // already here are not asked for again. Anything else left waits for the next day: nothing here is urgent.
        return if (r.isSuccess && c.roads.serverFailed && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    companion object {
        const val NAME = "roads-daily"
        private const val MAX_RETRIES = 5
        private const val MAX_RUN_MS = 7 * 60_000L

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<RoadsWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
        fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
    }
}
