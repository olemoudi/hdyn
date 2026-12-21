package es.makensi.hdyn.tracking

import android.content.Context
import es.makensi.hdyn.core.detect.DetectorEvent
import es.makensi.hdyn.core.detect.DetectorState
import es.makensi.hdyn.core.detect.Engine
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.data.KnowledgeRepo
import es.makensi.hdyn.data.SettingsStore
import es.makensi.hdyn.data.writeTextDurably
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.transit.StopsRepo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.File
import java.time.ZoneId

/**
 * The one door every position and activity goes through, from the service, the geofence, the
 * activity transitions and the watchdog alike. Serialised by a mutex; the detector state is
 * written after every step, so a process death never loses where the phone was.
 */
class Tracker(
    private val ctx: Context,
    private val knowledge: KnowledgeRepo,
    private val settings: SettingsStore,
    private val stops: StopsRepo,
) {
    private val mutex = Mutex()
    private val stateFile = File(ctx.filesDir, "detector.json")
    val journal = FileJournal(File(ctx.filesDir, "journal.jsonl"))
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val engine = Engine(journal, ZoneId.systemDefault()) { stops.lookup() }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<DetectorState> = _state

    /** The trip that just ended, for the UI's "just arrived" line and the notification. */
    private val _lastTrip = MutableStateFlow<Trip?>(null)
    val lastTrip: StateFlow<Trip?> = _lastTrip

    /** Probes that found no trip, for the walking back-off (rwilco: never poll for a phone carried around indoors). */
    private val emptyProbes = ArrayDeque<Long>()

    private fun load(): DetectorState = runCatching {
        if (stateFile.exists()) json.decodeFromString(DetectorState.serializer(), stateFile.readText()) else DetectorState()
    }.getOrElse { DiagLog.w("Tracker", "detector state unreadable, starting fresh"); DetectorState() }

    private fun save(s: DetectorState) {
        _state.value = s
        runCatching { writeTextDurably(stateFile, json.encodeToString(DetectorState.serializer(), s)) }
            .onFailure { DiagLog.w("Tracker", "state write failed: ${it.javaClass.simpleName}") }
    }

    /**
     * Other apps' positions ([PassiveWatch]) only confirm "still here" (they keep [StayAnchor.lastSeen] fresh,
     * which dates a later departure). One that looks like a departure is not acted on: a location broadcast
     * may not start the tracking service in the background; the geofence and activity transitions may.
     */
    suspend fun onPassive(fixes: List<Fix>) {
        val s = _state.value
        val stay = s.stay ?: return
        if (s.phase != Phase.STAYING) return
        val here = fixes.filter { f ->
            f.accM <= 100f && es.makensi.hdyn.core.geo.Geo.distanceM(stay.lat, stay.lon, f.lat, f.lon) <=
                es.makensi.hdyn.core.detect.TripDetector.STAY_RADIUS_M + minOf(f.accM.toDouble(), 50.0)
        }
        if (here.isNotEmpty()) onFixes(here, "passive")
    }

    suspend fun onFixes(fixes: List<Fix>, source: String) = mutex.withLock {
        if (settings.value.trackingPaused || fixes.isEmpty()) return@withLock
        knowledge.ensureLoaded()
        var s = _state.value
        val before = s.phase
        for (f in fixes.sortedBy { it.t }) {
            if (s.phase == Phase.MOVING && settings.value.transitStops) stops.want(f.lat, f.lon)
            var out = engine.onFix(s, knowledge.value, f)
            if (out.knowledge !== knowledge.value) {
                val k = out.knowledge
                knowledge.update { k }
            }
            s = out.state
            react(out.events, out.trip, source)
        }
        save(s)
        if (before != s.phase) DiagLog.i("Tracker", "phase $before→${s.phase} via $source")
    }

    suspend fun onActivity(events: List<ActivityEvent>) = mutex.withLock {
        if (settings.value.trackingPaused) return@withLock
        var s = _state.value
        for (e in events.sortedBy { it.t }) s = engine.onActivity(s, e)
        save(s)
        val moving = events.lastOrNull { it.enter && it.activity != Activity.STILL } ?: return@withLock
        if (s.phase == Phase.MOVING) return@withLock
        val now = System.currentTimeMillis()
        while (emptyProbes.isNotEmpty() && now - emptyProbes.first() > PROBE_BACKOFF_WINDOW_MS) emptyProbes.removeFirst()
        val onFoot = moving.activity == Activity.WALKING || moving.activity == Activity.RUNNING
        if (onFoot && emptyProbes.size >= PROBE_BACKOFF_COUNT) {
            DiagLog.i("Tracker", "walking ignored: ${emptyProbes.size} empty probes in the last hour (geofence still armed)")
            return@withLock
        }
        DiagLog.i("Tracker", "activity ${moving.activity} entered → probe")
        TrackingService.start(ctx, TrackingService.Mode.PROBE, "activity:${moving.activity}")
    }

    suspend fun onTick(now: Long) = mutex.withLock {
        knowledge.ensureLoaded()
        val out = engine.onTick(_state.value, knowledge.value, now)
        if (out.events.isEmpty()) return@withLock
        if (out.knowledge !== knowledge.value) { val k = out.knowledge; knowledge.update { k } }
        react(out.events, out.trip, "tick")
        save(out.state)
    }

    /** A probe ended without a departure: counted for the walking back-off. */
    fun probeFoundNothing() {
        synchronized(emptyProbes) { emptyProbes.addLast(System.currentTimeMillis()) }
        DiagLog.i("Tracker", "probe ended: still at the stay")
    }

    /** Forget the trip in progress and the stay (pause, restore). */
    suspend fun reset() = mutex.withLock {
        journal.clear()
        save(DetectorState())
    }

    private fun react(events: List<DetectorEvent>, trip: Trip?, source: String) {
        for (e in events) when (e) {
            is DetectorEvent.Started -> {
                DiagLog.i("Tracker", "trip started (dated ${(System.currentTimeMillis() - e.start) / 1000}s ago, doubt ${e.uncertaintyS}s) via $source")
                TrackingService.start(ctx, TrackingService.Mode.TRACK, "departure")
            }
            is DetectorEvent.Ended -> {
                DiagLog.i("Tracker", "trip ended ${(e.end - e.trip.start) / 60_000} min timedOut=${e.timedOut} legs=${trip?.legs?.size} mode=${trip?.mode}")
                _lastTrip.value = trip
                if (trip != null && settings.value.notifyTripEnd && !e.timedOut) TripNotifications.ended(ctx, trip)
                TrackingService.stop(ctx, "arrived")
            }
            is DetectorEvent.Cancelled -> {
                DiagLog.i("Tracker", "trip cancelled: ${e.why}")
                TrackingService.stop(ctx, "cancelled:${e.why}")
            }
            is DetectorEvent.StayChanged -> Fences.armStay(ctx, e.lat, e.lon)
        }
    }

    companion object {
        const val PROBE_BACKOFF_COUNT = 2
        const val PROBE_BACKOFF_WINDOW_MS = 60 * 60_000L
    }
}
