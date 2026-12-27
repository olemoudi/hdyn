package es.makensi.hdyn.data

import android.app.usage.StorageStatsManager
import android.os.Process
import android.os.storage.StorageManager
import es.makensi.hdyn.AppContainer
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.ui.map.OsmSetup
import java.io.File

/** What HDYN takes on this phone, in bytes. [total] is Android's own figure (Settings → Apps); the parts add up to it. */
data class StorageUse(
    val app: Long,
    val knowledge: Long,
    val steps: Long,
    val maps: Long,
    /** Transit stops, and the answers (and downloads under way) of the two comparisons. */
    val transport: Long,
    val log: Long,
    /** Copies set aside ([Leftovers.aside]). */
    val aside: Long,
    val total: Long,
) {
    /** Settings, Android's databases for scheduled work, compiled code, an update waiting. */
    val rest: Long get() = (total - app - knowledge - steps - maps - transport - log - aside).coerceAtLeast(0)

    companion object {
        /** Walks the app's folders: call off the main thread. */
        fun of(c: AppContainer): StorageUse {
            val ctx = c.app
            val knowledge = c.knowledge.sizeBytes()
            val steps = c.steps.sizeBytes()
            val maps = OsmSetup.cacheBytes(ctx)
            val transport = c.stops.sizeBytes() + c.roads.sizeBytes() + c.timetables.sizeBytes()
            val log = DiagLog.sizeBytes()
            val aside = Leftovers.aside(ctx.filesDir).sumOf { it.length() }
            // An app may ask about itself without any permission. dataBytes includes the cache.
            val stats = runCatching {
                ctx.getSystemService(StorageStatsManager::class.java).queryStatsForPackage(StorageManager.UUID_DEFAULT, ctx.packageName, Process.myUserHandle())
            }.getOrNull()
            val app = stats?.appBytes ?: File(ctx.applicationInfo.sourceDir).length()
            val data = stats?.dataBytes ?: ctx.dataDir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            val parts = knowledge + steps + maps + transport + log + aside
            return StorageUse(app, knowledge, steps, maps, transport, log, aside, app + maxOf(data, parts))
        }
    }
}
