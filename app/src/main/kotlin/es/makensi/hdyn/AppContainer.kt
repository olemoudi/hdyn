package es.makensi.hdyn

import android.app.Application
import android.content.Context
import es.makensi.hdyn.backup.BackupManager
import es.makensi.hdyn.backup.BackupRemote
import es.makensi.hdyn.backup.BackupWorker
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Summaries
import es.makensi.hdyn.core.analysis.Summary
import es.makensi.hdyn.core.analysis.TripFilter
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.data.KnowledgeRepo
import es.makensi.hdyn.data.SecretsStore
import es.makensi.hdyn.data.SettingsStore
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.diag.DiagSection
import es.makensi.hdyn.net.Http
import es.makensi.hdyn.tracking.ActivityWatch
import es.makensi.hdyn.tracking.BatteryLedger
import es.makensi.hdyn.tracking.Fences
import es.makensi.hdyn.tracking.OneShotFix
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.tracking.Tracker
import es.makensi.hdyn.tracking.TrackingService
import es.makensi.hdyn.tracking.WatchdogWorker
import es.makensi.hdyn.transit.StopsRepo
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.io.File
import java.time.ZoneId

/** What the screens read: computed off the main thread whenever the knowledge changes. */
data class Analysis(
    val knowledge: Knowledge = Knowledge(),
    val routes: List<Route> = emptyList(),
    val insights: List<Insight> = emptyList(),
    val summary: Summary? = null,
    val ready: Boolean = false,
)

/** Manual DI: one per process. */
class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> DiagLog.e("App", "uncaught in scope", e) })
    val settings = SettingsStore(File(app.filesDir, "settings.json"))
    val secrets = SecretsStore(app)
    val knowledge = KnowledgeRepo(app.filesDir)
    val ledger = BatteryLedger(app)
    val stops = StopsRepo(File(app.filesDir, "stops.json"), Http.client, scope) { settings.value.transitStops }
    val tracker = Tracker(app, knowledge, settings, stops)
    val backupRemote = BackupRemote(Http.client, token = { secrets.githubToken() })
    val backup = BackupManager(knowledge, settings, secrets, backupRemote)
    val zone: ZoneId get() = ZoneId.systemDefault()

    val analysis: StateFlow<Analysis> = combine(knowledge.flow, settings.flow) { k, s ->
        val routes = Routes.of(k, zone)
        val now = System.currentTimeMillis()
        Analysis(k, routes, Insights.of(k, routes, zone, s.dismissedInsights, now), Summaries.weekly(k, zone, now), ready = true)
    }.stateIn(scope, SharingStarted.Eagerly, Analysis())

    /** A route recomputed with a filter (route screen chips). */
    fun route(fromId: String, toId: String, filter: TripFilter): Route? {
        val k = knowledge.value
        val from = k.places.firstOrNull { it.id == fromId } ?: return null
        val to = k.places.firstOrNull { it.id == toId } ?: return null
        val trips = k.trips.filter { it.fromPlace == fromId && it.toPlace == toId }
        return Routes.route(from, to, trips, k.variantNames, zone, filter)
    }

    /** Everything that watches for trips: called on start, boot, permission grants and un-pausing. */
    suspend fun armTracking() {
        if (settings.value.trackingPaused || !Permissions.canTrack(app)) return
        WatchdogWorker.schedule(app)
        ActivityWatch.ensure(app)
        Fences.rearmIfStale(app)
        tracker.state.value.stay?.let { Fences.armStay(app, it.lat, it.lon) }
        if (tracker.state.value.phase == Phase.MOVING && !TrackingService.running) {
            TrackingService.start(app, TrackingService.Mode.TRACK, "resume")
        }
    }

    /** The app came to the screen: one cheap position so "where am I" is current (never GPS). */
    suspend fun onAppShown() {
        if (settings.value.trackingPaused || !Permissions.canTrack(app)) return
        if (tracker.state.value.phase == Phase.MOVING) return
        val fix = OneShotFix.get(app, allowGps = true, maxCacheAgeMs = 2 * 60_000L)
        if (fix == null) DiagLog.i("App", "no position on opening") else tracker.onFixes(listOf(fix), "app-shown")
    }

    suspend fun setPaused(paused: Boolean) {
        settings.update { it.copy(trackingPaused = paused) }
        if (paused) {
            TrackingService.stop(app, "paused")
            WatchdogWorker.cancel(app)
            ActivityWatch.stop(app)
            Fences.clear(app)
            tracker.reset()
            DiagLog.i("App", "tracking paused")
        } else {
            DiagLog.i("App", "tracking resumed")
            armTracking()
        }
    }

    // ── Edits from the UI ──────────────────────────────────────────────────────
    suspend fun setTripMode(tripId: String, mode: Mode?) = knowledge.update { KnowledgeOps.setUserMode(it, tripId, mode) }
    suspend fun setTripExcluded(tripId: String, excluded: Boolean) = knowledge.update { KnowledgeOps.setExcluded(it, tripId, excluded) }
    suspend fun deleteTrip(tripId: String) = knowledge.update { KnowledgeOps.deleteTrip(it, tripId) }
    suspend fun saveAnchor(p: Place) = knowledge.update { KnowledgeOps.upsertAnchor(it, p) }
    suspend fun updatePlace(p: Place) = knowledge.update { KnowledgeOps.updatePlace(it, p) }
    suspend fun removePlace(id: String) = knowledge.update { KnowledgeOps.removePlace(it, id) }
    suspend fun nameVariant(key: String, name: String?) = knowledge.update {
        it.copy(variantNames = if (name.isNullOrBlank()) it.variantNames - key else it.variantNames + (key to name.trim()))
    }
    suspend fun dismissInsight(id: String) = settings.update { it.copy(dismissedInsights = it.dismissedInsights + id) }

    /** Settings → backup "Validate": the repository exists, is private and the token can write to it. */
    suspend fun validateBackupRepo(repo: String): Result<Unit> = backupRemote.validate(repo)

    /** Settings → token "Validate": the token can read the app's own releases (updates). */
    suspend fun validateUpdatesToken(token: String): Boolean =
        es.makensi.hdyn.update.PrivateRepoSource(Http.client, token = { token }).validate(token)

    fun newPlaceId(): String = KnowledgeOps.newPlaceId(knowledge.value)

    // ── Diagnostics ────────────────────────────────────────────────────────────
    /** Privacy: no coordinates, no names; ids are learnt-place numbers, times are ages. */
    suspend fun diagSections(): List<DiagSection> {
        knowledge.ensureLoaded()
        val now = System.currentTimeMillis()
        val s = tracker.state.value
        val k = knowledge.value
        val st = settings.value
        fun age(t: Long?) = if (t == null || t == 0L) "-" else "${(now - t) / 60_000} min ago"
        val tracking = listOf(
            "phase=${s.phase} paused=${st.trackingPaused} service=${TrackingService.running}",
            "stay since=${age(s.stay?.since)} lastSeen=${age(s.stay?.lastSeen)} provisional=${s.stay?.provisional}",
            "trip start=${age(s.trip?.start)} doubt=${s.trip?.startUncertaintyS}s recent=${s.recent.size} journal=${tracker.journal.sizeBytes()}B",
            "lastFix=${age(s.lastFixAt)} lastActivity=${s.lastActivity?.activity} ${age(s.lastActivity?.t)}",
            "fence: ${Fences.status(app)}",
            "activity transitions: ${ActivityWatch.status(app)}",
            "permissions fine=${Permissions.fine(app)} background=${Permissions.background(app)} activity=${Permissions.activity(app)} batteryExempt=${Permissions.batteryExempt(app)} locationOn=${Permissions.locationOn(app)}" +
                if (!Permissions.canTrack(app)) " — CANNOT TRACK" else "",
        )
        val battery = ledger.lastDays(7).map { d -> "${d.date} gps=${d.gpsS / 60}min net=${d.netS / 60}min probes=${d.probes}" } +
            "budget gps=${st.gpsBudgetMin}min/day"
        val data = listOf(
            "trips=${k.trips.size} excluded=${k.trips.count { it.excluded }} byUser=${k.trips.count { it.modeByUser != null }} file=${knowledge.sizeBytes()}B",
            "modes " + k.trips.groupingBy { it.effectiveMode }.eachCount().entries.joinToString { "${it.key}=${it.value}" },
            "places=${k.places.size} anchors=${k.places.count { it.anchor }} frequent=${k.places.count { it.visits >= 2 }} ignored=${k.places.count { it.ignored }}",
            "routes=${analysis.value.routes.size} insights=${analysis.value.insights.size} dismissed=${st.dismissedInsights.size}",
            "last trips: " + k.trips.takeLast(5).joinToString { "${it.id.takeLast(6)} ${it.durationS / 60}m ${it.mode} doubt=${it.startUncertaintyS}s" },
            "transit stops opt-in=${st.transitStops} tiles=${stops.tileCount()}",
            "backup repo=${if (st.backupRepo.isBlank()) "unset" else "set"} auto=${st.autoBackup} last=${age(st.lastBackupAt)} error=${st.lastBackupError ?: "-"}" +
                " token=${!secrets.githubToken().isNullOrBlank()} passphrase=${!secrets.backupPassphrase().isNullOrBlank()}",
        )
        return listOf(DiagSection("Tracking", tracking), DiagSection("Battery (last 7 days)", battery), DiagSection("Data", data))
    }

    fun scheduleBackground() {
        BackupWorker.schedule(app)
    }
}

val Context.container: AppContainer get() = (applicationContext as HdynApp).container
