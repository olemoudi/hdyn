package es.makensi.hdyn.data

import java.io.IOException
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import es.makensi.hdyn.core.analysis.SavedView
import es.makensi.hdyn.core.battery.PowerLevel
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

const val MAX_VIEWS = 30

/**
 * Settings that change behaviour. Additive by construction: a new field has a default and old
 * files ignore it; secrets never live here (see [SecretsStore]).
 */
@Serializable
data class Settings(
    val trackingPaused: Boolean = false,
    /** Opt-in: download public transport stops (OpenStreetMap, by ~5 km tiles) to tell bus from car. */
    val transitStops: Boolean = false,
    /**
     * Opt-in: the place picker's map downloads OpenStreetMap tiles, so OSM's servers see which areas are
     * looked at (never the phone's position or tracks). Off until the user turns it on in the picker or Settings.
     */
    val mapTiles: Boolean = false,
    /**
     * Opt-in: compare the usual routes with the map's ways. Streets are downloaded from OpenStreetMap by grid
     * tiles, charging and on Wi-Fi only, and deleted once compared; the ways are worked out on the phone.
     */
    val compareWithMap: Boolean = false,
    /** Timetables of whole networks, compared on the phone (opt-in: a download from their publishers). */
    val compareTransit: Boolean = false,
    /** Owner/name of the user's private repository for the encrypted backup. */
    val backupRepo: String = "",
    val backupPath: String = "hdyn/knowledge.hdyn",
    val autoBackup: Boolean = true,
    val lastBackupAt: Long = 0,
    val lastBackupHash: String = "",
    val lastBackupError: String? = null,
    /** Size of the last backup, and of all those kept on GitHub after it. */
    val lastBackupBytes: Long = 0,
    val remoteBytes: Long = 0,
    val remoteCopies: Int = 0,
    /** Years uploaded as separate archives by the old format (0.1.1–0.1.2), to clean them up. */
    val archiveHashes: Map<String, String> = emptyMap(),
    /** The old one-file backup was removed from the repository after the first release-asset backup. */
    val oldFormatCleaned: Boolean = false,
    /**
     * A note at the end of each trip. Off unless asked for: HDYN speaks when it has something to suggest.
     * Replaced `notifyTripEnd` (on by default until 0.1.7), ignored if found.
     */
    val tripEndNote: Boolean = false,
    /** "Did you notice?": a silent notification when HDYN finds something new, at most one a day. */
    val notifyInsights: Boolean = true,
    /** Insight ids already notified (newest last, capped), so each is told once. */
    val notifiedInsights: List<String> = emptyList(),
    val lastInsightNotifyDay: String = "",
    /** Battery choice (Low/Medium/High): sets the daily GPS budget. Replaced `gpsBudgetMin` (0.1.0), ignored if found. */
    val power: PowerLevel = PowerLevel.MEDIUM,
    val dismissedInsights: Set<String> = emptySet(),
    val introDone: Boolean = false,
    /** When the user wants to be there, by route key: minutes of the day. */
    val arriveBy: Map<String, Int> = emptyMap(),
    /** Ways of looking at the trips the user kept (Explore), newest last, at most [MAX_VIEWS]. */
    val views: List<SavedView> = emptyList(),
    /** Steps a day to reach. */
    val stepGoal: Int = 8_000,
    /** Gives the length of a step, and with it the metres walked. */
    val heightCm: Int = es.makensi.hdyn.core.activity.Active.DEFAULT_HEIGHT_CM,
    /** Home's problem cards the user put away, by [es.makensi.hdyn.diag.Issue] name. */
    val hiddenIssues: Set<String> = emptySet(),
) {
    /** Minutes of GPS a day (unplugged) before the service falls back to Wi-Fi/cell positions. */
    val gpsBudgetMin: Int get() = power.gpsBudgetMin

    /** What a backup carries: no device state, no backup bookkeeping. */
    fun forBackup() = copy(
        trackingPaused = false, lastBackupAt = 0, lastBackupHash = "", lastBackupError = null, introDone = false,
        lastBackupBytes = 0, remoteBytes = 0, remoteCopies = 0,
        archiveHashes = emptyMap(), oldFormatCleaned = false, lastInsightNotifyDay = "", hiddenIssues = emptySet(),
    )
}

class SettingsStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val mutex = Mutex()
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<Settings> = _flow
    val value: Settings get() = _flow.value

    private fun load(): Settings = runCatching {
        if (file.exists()) json.decodeFromString(Settings.serializer(), String(readPatiently(file))) else Settings()
    }.getOrElse {
        setAside(file)
        DiagLog.w("Settings", "unreadable settings kept aside, defaults used: ${it.javaClass.simpleName}")
        Settings()
    }

    suspend fun update(f: (Settings) -> Settings) = mutex.withLock {
        val next = f(_flow.value)
        if (next == _flow.value) return@withLock
        // A full disk: nothing changes and Home says why ([StorageProblems]); thrown, it crashed the screen that asked.
        try { writeTextDurably(file, json.encodeToString(Settings.serializer(), next)) } catch (e: IOException) {
            DiagLog.e("Settings", "not saved", e)
            return@withLock
        }
        _flow.value = next
    }

    fun encode(s: Settings) = json.encodeToJsonElement(Settings.serializer(), s)
    fun decode(e: kotlinx.serialization.json.JsonElement) = json.decodeFromJsonElement(Settings.serializer(), e)
}
