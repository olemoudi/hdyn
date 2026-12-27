package es.makensi.hdyn.transit

import es.makensi.hdyn.core.detect.StopLookup
import es.makensi.hdyn.core.transit.StopTile
import es.makensi.hdyn.core.transit.Stops
import es.makensi.hdyn.core.store.KnowledgeCodec
import es.makensi.hdyn.data.writeDurably
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.net.await
import es.makensi.hdyn.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Public transport stops from OpenStreetMap's Overpass API, only with the user's consent
 * (Settings → transit stops). What leaves the phone is a ~5 × 4 km tile's corners, never a
 * position or a track; a tile is downloaded once and kept (stops change little), and a failed
 * one is not asked for again for an hour.
 */
class StopsRepo(
    private val file: File,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val tiles = ConcurrentHashMap<String, StopTile>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val writeLock = Mutex()
    @Volatile private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runCatching {
                if (file.exists()) json.decodeFromString(ListSerializer(StopTile.serializer()), readTiles()).forEach { tiles[it.key] = it }
            }.onFailure { DiagLog.w("Stops", "tile cache unreadable: ${it.javaClass.simpleName}") }
            loaded = true
        }
    }

    /** Gzipped since 0.1.15 (a third of the size); plain JSON before. */
    private fun readTiles(): String = file.readBytes().let { b -> String(if (b.size > 1 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()) KnowledgeCodec.gunzip(b) else b) }

    fun sizeBytes(): Long = file.length()

    fun lookup(): StopLookup {
        ensureLoaded()
        return Stops.lookup(HashMap(tiles))
    }

    fun tileCount(): Int { ensureLoaded(); return tiles.size }

    /** The tile under a position while travelling: fetched in the background if missing. */
    fun want(lat: Double, lon: Double) {
        if (!enabled()) return
        ensureLoaded()
        val key = Stops.tileKey(lat, lon)
        // Stops change: a tile older than a year is fetched again (once, when travelling through it).
        val have = tiles[key]
        if ((have != null && System.currentTimeMillis() - have.fetchedAt < REFRESH_MS) || !inFlight.add(key)) return
        val failed = failedAt[key]
        if (failed != null && System.currentTimeMillis() - failed < 3_600_000L) { inFlight.remove(key); return }
        scope.launch {
            try {
                fetch(key)
            } finally {
                inFlight.remove(key)
            }
        }
    }

    private suspend fun fetch(key: String) {
        val started = System.currentTimeMillis()
        runCatchingCancellable {
            val req = Request.Builder()
                .url(ENDPOINT)
                .post(FormBody.Builder().add("data", Stops.overpassQuery(key)).build())
                .build()
            http.newCall(req).await().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                Stops.parseOverpass(key, r.body!!.string(), System.currentTimeMillis())
            }
        }.onSuccess { tile ->
            tiles[key] = tile
            // Bounded for good: past MAX_TILES the tiles with fewest stops go first (countryside crossed once), so a
            // long drive does not push out the city the user lives in.
            if (tiles.size > MAX_TILES) tiles.values.filter { it.key != key }.sortedWith(compareBy({ it.coords.size / 40 }, { it.fetchedAt })).take(tiles.size - MAX_TILES).forEach { tiles.remove(it.key) }
            writeLock.withLock { writeDurably(file) { it.write(KnowledgeCodec.gzip(json.encodeToString(ListSerializer(StopTile.serializer()), tiles.values.toList()).toByteArray())) } }
            DiagLog.i("Stops", "tile fetched stops=${tile.coords.size / 2} in ${System.currentTimeMillis() - started} ms")
        }.onFailure {
            failedAt[key] = System.currentTimeMillis()
            DiagLog.w("Stops", "tile fetch failed: ${it.javaClass.simpleName} ${it.message?.take(60)}")
        }
    }

    fun clear() {
        tiles.clear(); file.delete()
    }

    companion object {
        const val MAX_TILES = 120
        const val REFRESH_MS = 365L * 86_400_000L
        const val ENDPOINT = "https://overpass-api.de/api/interpreter"
    }
}
