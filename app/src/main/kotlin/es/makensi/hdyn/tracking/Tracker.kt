package es.makensi.hdyn.tracking

import es.makensi.hdyn.core.detect.TripDetector
import es.makensi.hdyn.util.runCatchingCancellable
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
    private val engine = Engine(journal, { ZoneId.systemDefault() }) { stops.lookup() }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<DetectorState> = _state

    /** The trip that just ended, for the UI's "just arrived" line and the notification. */
    private val _lastTrip = MutableStateFlow<Trip?>(null)
    val lastTrip: StateFlow<Trip?> = _lastTrip

    /** Probes that found no trip, for the walking back-off (rwilco: never poll for a phone carried around indoors). */
    private val emptyProbes = ArrayDeque<Long>()

    private var lastMoving: Fix? = null

    private fun standing(a: Fix?, b: Fix): Boolean {
        val dt = (b.t - (a ?: return false).t) / 1000.0
        return dt in 4.0..90.0 && es.makensi.hdyn.core.geo.Geo.distanceM(a.lat, a.lon, b.lat, b.lon) < maxOf(15.0, dt)
    }

    private fun load(): DetectorState = runCatching {
        if (stateFile.exists()) json.decodeFromString(DetectorState.serializer(), stateFile.readText()) else DetectorState()
    }.getOrElse { DiagLog.w("Tracker", "detector state unreadable, starting fresh"); DetectorState() }

    init {
        // Left by a process that died right after saving a trip: raw positions do not outlive it.
        if (_state.value.phase != Phase.MOVING) journal.clear()
    }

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
        // A failure (a full disk) leaves state and journal as they were: the next fix tries the same arrival again.
        runCatchingCancellable { take(fixes, source) }.onFailure { DiagLog.e("Tracker", "fixes via $source not processed", it) }
    }

    private suspend fun take(fixes: List<Fix>, source: String) {
        knowledge.ensureLoaded()
        var s = _state.value
        val now = System.currentTimeMillis()
        if (fixes.any { kotlin.math.abs(now - it.t) < TripDetector.CLOCK_SLACK_MS }) {
            val healed = TripDetector.clockPutBack(s, now)
            if (healed !== s) { DiagLog.w("Tracker", "the clock was put back: detector re-dated"); s = healed; save(s) }
        }
        val before = s.phase
        for (f in fixes.sortedBy { it.t }) {
            // Stops only matter where the vehicle halts: asking all along a motorway fetched 110 tiles in one drive.
            if (s.phase == Phase.MOVING && settings.value.transitStops && standing(lastMoving, f)) stops.want(f.lat, f.lon)
            lastMoving = f
            var out = engine.onFix(s, knowledge.value, f)
            if (out.knowledge !== knowledge.value) {
                val k = out.knowledge
                knowledge.update { k }
            }
            s = out.state
            if (out.trip != null) { save(s); journal.clear() } // in this order: dying in between repeats a trip, never loses it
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
        if (events.maxByOrNull { it.t }?.let { it.enter && it.activity == Activity.STILL } == true) QuietCheckWorker.stoodStill(ctx)
        val moving = events.lastOrNull { it.enter && it.activity != Activity.STILL } ?: return@withLock
        if (s.phase == Phase.MOVING) return@withLock
        val now = System.currentTimeMillis()
        if (moving.activity == Activity.RUNNING) {
            // Nobody runs about the house: no back-off. Treated as walking, a run went unseen for 18 minutes (0.1.17).
            if (TripDetector.runningAtStay(s, now)) QuietCheckWorker.startRunning(ctx)
            return@withLock
        }
        while (emptyProbes.isNotEmpty() && now - emptyProbes.first() > PROBE_BACKOFF_WINDOW_MS) emptyProbes.removeFirst()
        val onFoot = moving.activity == Activity.WALKING
        if (onFoot && emptyProbes.size >= PROBE_BACKOFF_COUNT) {
            // Ignoring it altogether missed real departures after an hour of pacing about (0.1.8).
            DiagLog.i("Tracker", "walking after ${emptyProbes.size} empty checks in the last hour: one look if it goes on")
            QuietCheckWorker.ifItGoesOn(ctx)
            return@withLock
        }
        DiagLog.i("Tracker", "activity ${moving.activity} entered")
        QuietCheckWorker.start(ctx, "activity:${moving.activity}", strong = !onFoot)
    }

    suspend fun onTick(now: Long) = mutex.withLock {
        runCatchingCancellable { tick(now) }.onFailure { DiagLog.e("Tracker", "tick not processed", it) }
    }

    private suspend fun tick(now: Long) {
        knowledge.ensureLoaded()
        val out = engine.onTick(_state.value, knowledge.value, now)
        if (out.events.isEmpty()) return
        if (out.knowledge !== knowledge.value) { val k = out.knowledge; knowledge.update { k } }
        save(out.state)
        if (out.trip != null) journal.clear()
        react(out.events, out.trip, "tick")
    }

    /** The quiet checks ended without a departure: counted for the walking back-off. */
    fun probeFoundNothing() {
        synchronized(emptyProbes) { emptyProbes.addLast(System.currentTimeMillis()) }
        DiagLog.i("Tracker", "quiet checks ended: still at the stay")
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
                TrackingService.start(ctx, "departure")
            }
            is DetectorEvent.Ended -> {
                DiagLog.i("Tracker", "trip ended ${(e.end - e.trip.start) / 60_000} min timedOut=${e.timedOut} mode=${trip?.mode} ${trip?.shape()}")
                _lastTrip.value = trip
                if (trip != null && settings.value.tripEndNote && !e.timedOut) TripNotifications.ended(ctx, trip)
                TrackingService.stop(ctx, "arrived")
            }
            is DetectorEvent.Cancelled -> {
                DiagLog.i("Tracker", "trip cancelled: ${e.why} ${e.detail}")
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
