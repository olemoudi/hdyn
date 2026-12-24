package es.makensi.hdyn.transit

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
import es.makensi.hdyn.core.transit.MadridTransit
import es.makensi.hdyn.core.transit.TransitCheck
import es.makensi.hdyn.core.transit.TransitChecks
import es.makensi.hdyn.core.transit.TransitFeed
import es.makensi.hdyn.core.transit.TransitNet
import es.makensi.hdyn.data.writeTextDurably
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.net.await
import es.makensi.hdyn.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * What public transport offers on the user's routes, by the timetables, with their consent.
 *
 * Privacy: the published files of whole networks are downloaded, the same for everybody; nothing about places,
 * routes or hours leaves the phone. Battery: from [TimetablesWorker], only charging and on unmetered Wi-Fi.
 * Storage: the files (~23 MB, read without unpacking) are deleted when done; the answers are ~1 KB a route.
 */
class TimetablesRepo(
    private val file: File,
    private val dir: File,
    http: OkHttpClient,
    private val enabled: () -> Boolean,
    private val feeds: List<TransitFeed> = MadridTransit.FEEDS,
) {
    @Serializable
    private data class Stored(val loadedAt: Long = 0, val checks: List<TransitCheck> = emptyList())

    private val http = http.newBuilder().callTimeout(5, TimeUnit.MINUTES).readTimeout(60, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var stored = load()
    private val _flow = MutableStateFlow(stored.checks)
    val flow: StateFlow<List<TransitCheck>> = _flow

    @Volatile var lastRun: Pair<Long, String>? = null
        private set

    /** Some timetable could not be fetched: worth another try soon. */
    @Volatile var serverFailed = false
        private set

    private fun load(): Stored = runCatching { if (file.exists()) json.decodeFromString(Stored.serializer(), file.readText()) else Stored() }
        .getOrElse { DiagLog.w("Timetables", "answers unreadable: ${it.javaClass.simpleName}"); Stored() }

    fun sizeBytes(): Long = file.length() + (dir.listFiles()?.sumOf { it.length() } ?: 0L)

    fun dueCount(routes: List<Route>, zone: ZoneId, now: Long) = TransitChecks.due(routes, stored.checks, stored.loadedAt, now, zone).size

    /**
     * Works out the routes that are due. A network that cannot be fetched stops the run, to be retried, unless
     * [settle]: then the rest is used and the answer says what it lacks.
     */
    suspend fun run(
        routes: List<Route>, paceMps: Double, zone: ZoneId, settle: Boolean, mayGoOn: () -> Boolean, now: () -> Long = System::currentTimeMillis,
    ): Unit = mutex.withLock {
        withContext(Dispatchers.IO) {
            serverFailed = false
            if (!enabled()) return@withContext
            val due = TransitChecks.due(routes, stored.checks, stored.loadedAt, now(), zone)
            if (due.isEmpty()) { dir.deleteRecursively(); return@withContext }
            // A file from days ago (a run that never got to finish) is fetched again.
            dir.listFiles()?.forEach { if (now() - it.lastModified() > STALE_MS) it.delete() }
            val started = System.currentTimeMillis()
            var why = "done"
            var done = 0
            try {
                val missing = HashSet<TransitNet>()
                for (f in feeds) {
                    if (!enabled() || !mayGoOn()) { why = "stopped"; break }
                    if (!zip(f.net).exists() && !download(f)) missing += f.net
                }
                if (why == "done" && missing.isNotEmpty() && (!settle || missing.size == feeds.size)) { serverFailed = true; why = "without ${missing.joinToString("+")}" }
                if (why == "done") {
                    val today = Instant.ofEpochMilli(now()).atZone(zone).toLocalDate()
                    val go = { enabled() && mayGoOn() }
                    val checks = TransitChecks.check(due, paceMps, now(), today, go) { b ->
                        missing + feeds.filter { it.net !in missing }.mapNotNull { f ->
                            // One unreadable network does not spoil the others; its file is not trusted again.
                            runCatching { ZipFile(zip(f.net)).use { z -> b.add(f) { n -> z.getEntry(n)?.let(z::getInputStream) } } }
                                .onFailure { DiagLog.w("Timetables", "${f.net} unreadable: ${it.javaClass.simpleName} ${it.message?.take(40)}"); zip(f.net).delete() }
                                .fold({ n -> if (n == 0) { DiagLog.w("Timetables", "${f.net}: no trips"); f.net } else null }, { f.net })
                        }
                    }
                    done = checks.size
                    if (done < due.size) why = "stopped"
                    if (enabled()) {
                        val s = Stored(if (done == due.size) now() else stored.loadedAt, TransitChecks.keep(checks + stored.checks, routes.map { it.key }.toSet()))
                        writeTextDurably(file, json.encodeToString(Stored.serializer(), s))
                        stored = s; _flow.value = s.checks
                    }
                    for (c in checks) DiagLog.i("Timetables", "checked ${c.day} status=${c.status} total=${c.totalS}s walk=${c.walkS}s wait=${c.waitS}s rides=${c.legs.size} nets=${c.legs.map { it.net }.distinct()} missing=${c.missing} expired=${c.expired}")
                }
            } catch (e: OutOfMemoryError) {
                why = "out of memory"
            }
            if (why != "stopped" && !serverFailed || !enabled()) dir.deleteRecursively()
            DiagLog.i("Timetables", "run: $done of ${due.size} routes, $why, ${(System.currentTimeMillis() - started) / 1000}s, kept ${sizeBytes() / 1024} KB")
            lastRun = now() to "$done/${due.size} $why"
        }
    }

    private fun zip(n: TransitNet) = File(dir, "${n.name}.zip")

    private suspend fun download(f: TransitFeed): Boolean {
        for ((i, url) in f.urls.withIndex()) {
            val ok = runCatchingCancellable {
                http.newCall(Request.Builder().url(url).build()).await().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    dir.mkdirs()
                    val part = File(dir, "${f.net.name}.part")
                    try {
                        part.outputStream().use { out ->
                            r.body!!.byteStream().use { s ->
                                val buf = ByteArray(1 shl 16); var n = 0L
                                while (true) { val k = s.read(buf); if (k < 0) break; n += k; if (n > MAX_FILE_BYTES) throw IOException("too big"); out.write(buf, 0, k) }
                            }
                        }
                        // A withdrawn file answers 200 with an error page.
                        ZipFile(part).use { z -> if (z.getEntry("stop_times.txt") == null) throw IOException("not a timetable") }
                        if (!part.renameTo(zip(f.net))) throw IOException("rename")
                    } finally {
                        part.delete()
                    }
                }
            }.onFailure { DiagLog.i("Timetables", "${f.net} source ${i + 1}: ${it.javaClass.simpleName} ${it.message?.take(40)}") }.isSuccess
            if (ok) return true
        }
        return false
    }

    /** Turned off: nothing of it stays on the phone. */
    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) { dir.deleteRecursively(); file.delete(); stored = Stored(); _flow.value = emptyList() }
    }

    companion object {
        const val MAX_FILE_BYTES = 60L * 1024 * 1024
        const val STALE_MS = 2 * 86_400_000L
    }
}

/** Looks daily, charging and on unmetered Wi-Fi, whether a route is due; downloads about once a month. */
class TimetablesWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        if (!c.settings.value.compareTransit) return Result.success()
        c.knowledge.ensureLoaded()
        val power = applicationContext.getSystemService(BatteryManager::class.java)
        val net = applicationContext.getSystemService(ConnectivityManager::class.java)
        val started = System.currentTimeMillis()
        val lastTry = runAttemptCount >= MAX_RETRIES
        val r = runCatchingCancellable {
            c.timetables.run(
                c.routesNow(), TransitChecks.pace(c.knowledge.value), c.zone, settle = lastTry,
                mayGoOn = { power.isCharging && !net.isActiveNetworkMetered && System.currentTimeMillis() - started < MAX_RUN_MS },
            )
        }.onFailure { DiagLog.e("Timetables", "run failed", it) }
        return if (r.isSuccess && c.timetables.serverFailed && !lastTry) Result.retry() else Result.success()
    }

    companion object {
        const val NAME = "timetables-daily"
        private const val MAX_RETRIES = 3
        private const val MAX_RUN_MS = 7 * 60_000L

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<TimetablesWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresCharging(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
        fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
    }
}
