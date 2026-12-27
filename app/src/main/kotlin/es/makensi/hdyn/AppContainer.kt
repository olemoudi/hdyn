package es.makensi.hdyn

import es.makensi.hdyn.core.places.PlaceMerge
import es.makensi.hdyn.diag.Cpu
import es.makensi.hdyn.diag.Issue
import es.makensi.hdyn.data.StorageUse
import es.makensi.hdyn.data.Leftovers
import kotlinx.coroutines.withContext
import android.app.Application
import android.content.Context
import es.makensi.hdyn.backup.BackupManager
import es.makensi.hdyn.backup.BackupRemote
import es.makensi.hdyn.backup.BackupWorker
import es.makensi.hdyn.core.analysis.Departures
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Insights
import es.makensi.hdyn.core.analysis.Leave
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Routes
import es.makensi.hdyn.core.analysis.Summaries
import es.makensi.hdyn.core.analysis.Summary
import es.makensi.hdyn.core.analysis.Trials
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.analysis.Explore
import es.makensi.hdyn.core.analysis.Naming
import es.makensi.hdyn.core.analysis.Unnamed
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.core.analysis.PlaceStats
import es.makensi.hdyn.core.analysis.PlaceTime
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.core.battery.BatteryCost
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.store.Retention
import es.makensi.hdyn.data.KnowledgeRepo
import es.makensi.hdyn.data.SecretsStore
import es.makensi.hdyn.data.SettingsStore
import es.makensi.hdyn.data.StepsStore
import es.makensi.hdyn.tracking.StepCounter
import es.makensi.hdyn.ui.InsightText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.launch
import es.makensi.hdyn.data.SharedPoints
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.diag.DiagSection
import es.makensi.hdyn.net.Http
import es.makensi.hdyn.tracking.ActivityWatch
import es.makensi.hdyn.tracking.BatteryLedger
import es.makensi.hdyn.tracking.Fences
import es.makensi.hdyn.tracking.OneShotFix
import es.makensi.hdyn.tracking.Permissions
import es.makensi.hdyn.tracking.PassiveWatch
import es.makensi.hdyn.tracking.Tracker
import es.makensi.hdyn.tracking.TrackingService
import es.makensi.hdyn.tracking.TripNotifications
import es.makensi.hdyn.tracking.WatchdogWorker
import es.makensi.hdyn.transit.StopsRepo
import es.makensi.hdyn.core.roads.MapAdvice
import es.makensi.hdyn.core.transit.TransitAdvice
import es.makensi.hdyn.transit.TimetablesRepo
import es.makensi.hdyn.transit.TimetablesWorker
import es.makensi.hdyn.roads.RoadsRepo
import es.makensi.hdyn.roads.RoadsWorker
import es.makensi.hdyn.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.io.File
import java.time.ZoneId

/** What the screens read: computed off the main thread whenever the knowledge changes. */
data class Analysis(
    val knowledge: Knowledge = Knowledge(),
    val routes: List<Route> = emptyList(),
    val insights: List<Insight> = emptyList(),
    val summary: Summary? = null,
    /** What the map says, by [Route.key]; empty unless the user turned it on. */
    val map: Map<String, MapAdvice> = emptyMap(),
    /** What the timetables say, by [Route.key]; empty unless the user turned it on. */
    val transit: Map<String, TransitAdvice> = emptyMap(),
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
    val roads = RoadsRepo(File(app.filesDir, "mapchecks.json"), File(app.cacheDir, "roads"), Http.client, enabled = { settings.value.compareWithMap })
    val timetables = TimetablesRepo(File(app.filesDir, "transitchecks.json"), File(app.cacheDir, "timetables"), Http.client, enabled = { settings.value.compareTransit })
    val tracker = Tracker(app, knowledge, settings, stops)
    val backupRemote = BackupRemote(Http.client, token = { secrets.githubToken() })
    val steps = StepsStore(app, File(app.filesDir, "steps.json"))
    val backup = BackupManager(knowledge, settings, secrets, backupRemote, steps, onRestored = ::afterRestore)
    val sharedPoints = SharedPoints(scope)
    /** A route a notification asked to open, until the UI takes it. */
    val openRoute = MutableStateFlow<String?>(null)
    /** The last long stretch without a position ([Issue.GAP]), from when to when, as found on opening the app. */
    val gap = MutableStateFlow<Pair<Long, Long>?>(null)
    val zone: ZoneId get() = ZoneId.systemDefault()

    // Only the settings analysis reads: other settings writes (backup times, notified insights) must not redo it.
    val analysis: StateFlow<Analysis> = combine(knowledge.flow, settings.flow.map { it.dismissedInsights }.distinctUntilChanged(), roads.flow, timetables.flow) { k, dismissed, checks, tables ->
        val routes = Routes.of(k, zone)
        val now = System.currentTimeMillis()
        val byRoute = checks.associateBy { it.routeKey }
        val advice = routes.mapNotNull { MapAdvice.of(it, byRoute[it.key]) }
        val byRouteT = tables.associateBy { it.routeKey }
        val transit = routes.mapNotNull { TransitAdvice.of(it, byRouteT[it.key]) }
        Analysis(
            k, routes, Insights.of(k, routes, zone, dismissed, now, advice, transit), Summaries.weekly(k, zone, now),
            advice.associateBy { it.route.key }, transit.associateBy { it.route.key }, ready = true,
        )
    }.stateIn(scope, SharingStarted.Eagerly, Analysis())

    init {
        // Analysis is recomputed when the knowledge changes (a trip ended): the moment something new can appear.
        scope.launch {
            analysis.collect {
                if (!it.ready) return@collect
                if (it.knowledge.trials.any { t -> t.endedAt == null }) knowledge.update { k -> Trials.settle(k, Routes.of(k, zone), zone, System.currentTimeMillis()) }
                tellNewInsight()
            }
        }
    }

    /**
     * "Hey, did you notice?" — the advice worth most not told yet, or a trial's answer, as one silent notification,
     * at most one a day and in the evening, when there is time to read it and tomorrow's trip to try it on. The rest
     * wait on Home. Not while the app is open: it is on screen. Called when the analysis changes and by the watchdog.
     */
    suspend fun tellNewInsight() {
        val s = settings.value
        if (!s.notifyInsights) return
        val insights = analysis.first { it.ready }.insights.filter { it is Insight.Advice || it is Insight.TrialResult }
        val fresh = insights.firstOrNull { it.id !in s.notifiedInsights } ?: return
        val today = java.time.LocalDate.now().toString()
        val visible = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!visible && (s.lastInsightNotifyDay == today || java.time.LocalTime.now().hour !in TELL_HOURS)) return
        val routeKey = when (fresh) { is Insight.Advice -> fresh.route.key; is Insight.TrialResult -> fresh.route.key; else -> return }
        val posted = !visible && InsightText.of(app, fresh).let { (title, body) -> TripNotifications.insight(app, title, body, routeKey) }
        DiagLog.i("Insights", "new ${fresh.id.substringBefore(':')} ${if (posted) "notified" else if (visible) "shown in app" else "not notified (no permission)"}")
        settings.update {
            it.copy(
                notifiedInsights = (it.notifiedInsights + insights.filter { visible }.map { i -> i.id } + fresh.id).distinct().takeLast(300),
                lastInsightNotifyDay = if (posted) today else it.lastInsightNotifyDay,
            )
        }
    }

    /** The next usual trip and when to leave for it; null when none is expected. */
    fun nextLeave(now: Long = System.currentTimeMillis()): Leave? {
        val a = analysis.value
        val s = tracker.state.value
        val here = s.stay?.takeIf { s.phase == Phase.STAYING }?.let { Places.match(a.knowledge.places, it.lat, it.lon)?.id }
        return Departures.next(a.knowledge, a.routes, zone, now, here, settings.value.arriveBy)
    }

    /** When to leave on [r] the next day there is enough to say (weekdays and weekends differ). */
    fun leaveOn(r: Route): Leave? {
        val today = java.time.LocalDate.now()
        return (0L..6L).firstNotNullOfOrNull { Departures.leave(r, today.plusDays(it), zone, System.currentTimeMillis(), settings.value.arriveBy[r.key]) }
    }

    suspend fun setArriveBy(routeKey: String, minute: Int?) = settings.update {
        it.copy(arriveBy = if (minute == null) it.arriveBy - routeKey else it.arriveBy + (routeKey to minute))
    }

    suspend fun startTrial(t: Trial) = knowledge.update { Trials.start(it, t) }
    suspend fun dropTrial(id: String) = knowledge.update { Trials.drop(it, id, System.currentTimeMillis()) }

    /** An older backup gets the one-time corrections again, and the opt-ins it brought get their jobs. */
    private suspend fun afterRestore() {
        app.getSharedPreferences("maintenance", Context.MODE_PRIVATE).edit().clear().apply()
        maintain()
        scheduleBackground()
    }

    /** A route recomputed with the filters of its screen. */
    fun route(fromId: String, toId: String, view: TripView): Route? {
        val k = knowledge.value
        val from = k.places.firstOrNull { it.id == fromId } ?: return null
        val to = k.places.firstOrNull { it.id == toId } ?: return null
        val trips = k.trips.filter { it.fromPlace == fromId && it.toPlace == toId }
        val today = java.time.LocalDate.now()
        return Routes.route(from, to, trips, k.variantNames, zone) { Explore.accepts(view, it, zone, today) }
    }

    fun routesNow(): List<Route> = Routes.of(knowledge.value, zone)

    /** "Compare with the map": on schedules the daily check (charging, Wi-Fi); off deletes all it left. */
    suspend fun setCompareWithMap(on: Boolean) {
        settings.update { it.copy(compareWithMap = on) }
        if (on) RoadsWorker.schedule(app) else { RoadsWorker.cancel(app); roads.clear() }
    }

    /** "Compare with public transport": as above, with the timetables. */
    suspend fun setCompareTransit(on: Boolean) {
        settings.update { it.copy(compareTransit = on) }
        if (on) TimetablesWorker.schedule(app) else { TimetablesWorker.cancel(app); timetables.clear() }
    }

    /**
     * Everything that watches for trips: called on start, boot, permission grants and un-pausing. [force] after a
     * boot or an update of the app: Play Services drops the registrations then, however recent ours look.
     */
    suspend fun armTracking(force: Boolean = false) {
        if (settings.value.trackingPaused || !Permissions.canTrack(app)) return
        WatchdogWorker.schedule(app)
        ActivityWatch.ensure(app, force)
        PassiveWatch.ensure(app, force)
        val stay = tracker.state.value.stay
        if (stay != null) Fences.armStay(app, stay.lat, stay.lon, force) else if (force) Fences.rearm(app)
        if (!force) Fences.rearmIfStale(app)
        if (tracker.state.value.phase == Phase.MOVING && !TrackingService.running) {
            TrackingService.start(app, "resume")
        }
    }

    /** The app came to the screen: one cheap position so "where am I" is current (never GPS). */
    suspend fun onAppShown() {
        ledger.sample("shown")
        maintain()
        steps.sample("shown")
        if (settings.value.trackingPaused || !Permissions.canTrack(app)) return
        if (tracker.state.value.phase == Phase.MOVING) return
        val now = System.currentTimeMillis()
        tracker.state.value.lastFixAt?.let { if (now - it > Issue.GAP_MS) { gap.value = it to now; DiagLog.w("App", "no position for ${(now - it) / 3_600_000} h") } }
        val fix = OneShotFix.get(app, allowGps = true, maxCacheAgeMs = 2 * 60_000L)
        if (fix == null) DiagLog.i("App", "no position on opening") else tracker.onFixes(listOf(fix), "app-shown")
    }

    suspend fun setPaused(paused: Boolean) {
        settings.update { it.copy(trackingPaused = paused) }
        if (paused) {
            TrackingService.stop(app, "paused")
            WatchdogWorker.cancel(app)
            ActivityWatch.stop(app)
            PassiveWatch.stop(app)
            Fences.clear(app)
            tracker.reset()
            DiagLog.i("App", "tracking paused")
        } else {
            DiagLog.i("App", "tracking resumed")
            armTracking()
        }
    }

    // ── Edits from the UI ──────────────────────────────────────────────────────
    suspend fun setTripMode(tripId: String, mode: Mode?) {
        // A correction is the best clue to a wrong rule: what the trip looked like goes in the log (no places).
        knowledge.value.trips.firstOrNull { it.id == tripId }?.let { DiagLog.i("Edit", "trip mode ${it.effectiveMode}→${mode ?: "automatic"}; ${it.shape()}") }
        knowledge.update { KnowledgeOps.setUserMode(it, tripId, mode) }
    }
    suspend fun setTripExcluded(tripId: String, excluded: Boolean) = knowledge.update { KnowledgeOps.setExcluded(it, tripId, excluded) }
    suspend fun deleteTrip(tripId: String) = knowledge.update { KnowledgeOps.deleteTrip(it, tripId) }
    /**
     * A user's edit that must outlive the screen that asked for it. A dialog's own coroutine scope is cancelled
     * the moment it closes — which is right after "Save" — so an edit launched there was sometimes lost
     * (0.1.1: a third anchor never appeared). [what] is for the log: a kind, never content.
     */
    fun edit(what: String, block: suspend AppContainer.() -> Unit) {
        scope.launch {
            runCatchingCancellable { block() }
                .onSuccess { DiagLog.i("Edit", "$what saved") }
                .onFailure { DiagLog.e("Edit", "$what failed", it) }
        }
    }

    suspend fun ignoreSpot(lat: Double, lon: Double) = knowledge.update { KnowledgeOps.ignoreSpot(it, lat, lon) }

    /** Time per place, counting the stay going on now. Cheap (rebuilt from trips); call per screen and minute. */
    fun placeStats(now: Long = System.currentTimeMillis()): Map<String, PlaceStats> {
        val s = tracker.state.value
        val k = knowledge.value
        val here = s.stay?.takeIf { s.phase == Phase.STAYING }?.let { Places.match(k.places, it.lat, it.lon)?.id }
        return PlaceTime.stats(k, zone, now, here)
    }

    /** "Name this place?", the most used first. Reads every trip of three months: call off the main thread. */
    fun toName(): List<Unnamed> {
        val s = tracker.state.value
        val k = knowledge.value
        val here = s.stay?.takeIf { s.phase == Phase.STAYING }?.let { Places.match(k.places, it.lat, it.lon)?.id }
        return Naming.suggestions(k, zone, System.currentTimeMillis(), settings.value.dismissedInsights, here)
    }

    /** Saved, and joined with whatever turns out to be the same place. */
    suspend fun saveAnchor(p: Place) = joinPlaces { k ->
        val isNew = k.places.none { it.id == p.id }
        val m = PlaceMerge.merge(KnowledgeOps.upsertAnchor(k, p), saved = p.id, isNew = isNew)
        if (m.renamed.isEmpty()) m else m.copy(knowledge = KnowledgeOps.relink(m.knowledge))
    }

    private suspend fun joinPlaces(f: (Knowledge) -> PlaceMerge.Merged) {
        var gone = emptyMap<String, String>()
        knowledge.update { k -> f(k).also { gone = it.renamed }.knowledge }
        if (gone.isEmpty()) return
        DiagLog.i("Places", "joined as the same place: ${gone.entries.joinToString { "${it.key}→${it.value}" }}")
        settings.update { s ->
            s.copy(
                arriveBy = s.arriveBy.mapKeys { PlaceMerge.rename(it.key, gone) },
                views = s.views.map { PlaceMerge.rename(it, gone) },
                dismissedInsights = s.dismissedInsights.map { PlaceMerge.rename(it, gone) }.toSet(),
                notifiedInsights = s.notifiedInsights.map { PlaceMerge.rename(it, gone) }.distinct(),
            )
        }
    }

    suspend fun updatePlace(p: Place) = knowledge.update { KnowledgeOps.updatePlace(it, p) }
    suspend fun removePlace(id: String) = knowledge.update { KnowledgeOps.removePlace(it, id) }
    suspend fun nameVariant(key: String, name: String?) = knowledge.update {
        it.copy(variantNames = if (name.isNullOrBlank()) it.variantNames - key else it.variantNames + (key to name.trim()))
    }
    suspend fun dismissInsight(id: String) = settings.update { it.copy(dismissedInsights = (it.dismissedInsights + id).toList().takeLast(500).toSet()) }

    /** Settings → backup "Check access": the repository exists, is private and the token can write to it. */
    suspend fun validateBackupRepo(repo: String): Result<Unit> = backupRemote.validate(repo)

    /** Settings → token "Check access": the token can read the app's own releases (updates). */
    suspend fun validateUpdatesToken(token: String): Boolean =
        es.makensi.hdyn.update.PrivateRepoSource(Http.client, token = { token }).validate(token)

    /**
     * Once a day (from the watchdog, already awake): thin old tracks and forget places seen once long ago,
     * so the knowledge file stays small for years ([Retention]). Logs sizes, never content.
     */
    suspend fun maintain() {
        val prefs = app.getSharedPreferences("maintenance", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("startsRefined", false)) {
            knowledge.ensureLoaded()
            val before = knowledge.value
            val after = knowledge.update { KnowledgeOps.refineStoredStarts(it) }
            DiagLog.i("Maintain", "doubtful departures re-timed: ${after.trips.count { it.startEstimated } - before.trips.count { it.startEstimated }}")
            prefs.edit().putBoolean("startsRefined", true).apply()
        }
        if (!prefs.getBoolean("vehiclesRejudged2", false)) {
            knowledge.ensureLoaded()
            val before = knowledge.value
            val after = knowledge.update { KnowledgeOps.reclassifyVehicles(it) }
            DiagLog.i("Maintain", "vehicle trips judged again: ${after.trips.zip(before.trips).count { (a, b) -> a.mode != b.mode }} changed")
            prefs.edit().putBoolean("vehiclesRejudged2", true).apply()
        }
        // Learnt centres drift, and older versions kept neighbours apart.
        knowledge.ensureLoaded()
        joinPlaces { PlaceMerge.merge(it) }
        val today = java.time.LocalDate.now().toString()
        if (prefs.getString("compactedOn", null) == today) return
        knowledge.ensureLoaded()
        val before = knowledge.value
        val sizeBefore = knowledge.sizeBytes()
        val after = knowledge.update { Retention.compact(it, System.currentTimeMillis(), zone) }
        if (after !== before) {
            DiagLog.i("Maintain", "compacted ${sizeBefore / 1024} KB → ${knowledge.sizeBytes() / 1024} KB places ${before.places.size}→${after.places.size}")
        }
        val left = withContext(Dispatchers.IO) { Leftovers.sweep(app.filesDir, System.currentTimeMillis()) }
        if (left > 0) DiagLog.i("Maintain", "leftover files deleted: $left")
        prefs.edit().putString("compactedOn", today).apply()
    }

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
            "passive positions: ${PassiveWatch.status(app)}",
            "permissions fine=${Permissions.fine(app)} background=${Permissions.background(app)} activity=${Permissions.activity(app)} batteryExempt=${Permissions.batteryExempt(app)} locationOn=${Permissions.locationOn(app)}" +
                if (!Permissions.canTrack(app)) " — CANNOT TRACK" else "",
        )
        val sum = ledger.summary()
        val today = ledger.day()
        val battery = listOfNotNull(
            "HDYN ~${BatteryCost.fmt(sum.avgPct)}%/day avg over ${sum.days} days, max ${BatteryCost.fmt(sum.maxPct)}% on ${sum.maxDay ?: "-"}" +
                ", today ${BatteryCost.fmt(sum.todayPct)}% (estimated, unplugged only)",
            sum.phonePctPerDay?.let { "phone ${BatteryCost.fmt(it)}%/day off the charger (${sum.observedH.toInt()} h observed)" }
                ?: "phone drain: under 6 h of unplugged samples yet",
            Cpu.summary(),
            "level ${st.power} budget ${st.gpsBudgetMin} min; today gps ${today.gpsS / 60} min (+${ledger.gpsPluggedS() / 60} on charger) net ${today.netS / 60} min probes ${today.probes}" +
                "; capacity ${ledger.capacityMah().toInt()} mAh ${if (ledger.capacityMeasured()) "measured" else "assumed"}" +
                if (today.gpsS / 60 >= st.gpsBudgetMin) " — GPS BUDGET SPENT" else "",
        )
        val data = listOf(
            "trips=${k.trips.size} excluded=${k.trips.count { it.excluded }} byUser=${k.trips.count { it.modeByUser != null }} file=${knowledge.sizeBytes()}B",
            "modes " + k.trips.groupingBy { it.effectiveMode }.eachCount().entries.joinToString { "${it.key}=${it.value}" },
            "places=${k.places.size} anchors=${k.places.count { it.anchor }} frequent=${k.places.count { it.visits >= 2 }} ignored=${k.places.count { it.ignored }}",
            "routes=${analysis.value.routes.size} insights=${analysis.value.insights.groupingBy { it.id.substringBefore(':') }.eachCount()} dismissed=${st.dismissedInsights.size}",
            "trials=${k.trials.groupingBy { it.outcome?.name ?: "going on" }.eachCount()} arrival times set=${st.arriveBy.size}",
            "last trips: " + k.trips.takeLast(5).joinToString { "${it.id.takeLast(6)} ${it.durationS / 60}m ${it.mode} doubt=${it.startUncertaintyS}s" },
            withContext(Dispatchers.IO) { StorageUse.of(this@AppContainer) }.let { u ->
                "storage KB total=${u.total / 1024} app=${u.app / 1024} knowledge=${u.knowledge / 1024} steps=${u.steps / 1024} maps=${u.maps / 1024} transport=${u.transport / 1024} log=${u.log / 1024} aside=${u.aside / 1024} rest=${u.rest / 1024}; last backup=${st.lastBackupBytes / 1024} on GitHub=${st.remoteBytes / 1024} in ${st.remoteCopies}"
            },
            "transit stops opt-in=${st.transitStops} tiles=${stops.tileCount()}",
            "map tiles opt-in=${st.mapTiles}",
            "compare with map opt-in=${st.compareWithMap} answers=${roads.flow.value.groupingBy { it.status }.eachCount()} stored=${roads.sizeBytes() / 1024} KB" +
                " lastRun=${roads.lastRun?.let { age(it.first) + " " + it.second } ?: "-"} due=${es.makensi.hdyn.core.roads.MapChecks.due(analysis.value.routes, roads.flow.value, now).size}",
            "compare with transit opt-in=${st.compareTransit} answers=${timetables.flow.value.groupingBy { it.status }.eachCount()} stored=${timetables.sizeBytes() / 1024} KB" +
                " lastRun=${timetables.lastRun?.let { age(it.first) + " " + it.second } ?: "-"} due=${timetables.dueCount(analysis.value.routes, zone, now)}",
            steps.flow.value.let { d ->
                val today = java.time.LocalDate.now()
                "steps sensor=${StepCounter.available(app)} today=${d[today] ?: 0} days=${d.size} lastReading=${age(steps.lastReadingAt().takeIf { it > 0 })}"
            },
            "backup repo=${if (st.backupRepo.isBlank()) "unset" else "set"} auto=${st.autoBackup} last=${age(st.lastBackupAt)} error=${st.lastBackupError ?: "-"}" +
                " token=${!secrets.githubToken().isNullOrBlank()} passphrase=${!secrets.backupPassphrase().isNullOrBlank()}",
        )
        return listOf(DiagSection("Tracking", tracking), DiagSection("Battery (last 14 days)", battery), DiagSection("Data", data))
    }

    fun scheduleBackground() {
        BackupWorker.schedule(app)
        if (settings.value.compareWithMap) RoadsWorker.schedule(app)
        if (settings.value.compareTransit) TimetablesWorker.schedule(app)
    }
}

/** When findings are told. */
private val TELL_HOURS = 19..21

val Context.container: AppContainer get() = (applicationContext as HdynApp).container
