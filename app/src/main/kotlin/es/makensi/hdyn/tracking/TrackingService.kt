package es.makensi.hdyn.tracking

import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import es.makensi.hdyn.container
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The only place HDYN reads positions continuously, and only while a trip is under way.
 *
 * PROBE: something said "moving" (an activity, the geofence). Wi-Fi/cell positions every 15 s
 * for up to [PROBE_MAX_MS]; if the detector sees a departure it becomes TRACK, otherwise it stops.
 * TRACK: GPS every 10 s until the detector finds the arrival. With no fix for [DARK_MS] (a
 * tunnel, the metro) it drops to Wi-Fi/cell every 30 s rather than keep the GPS searching, and
 * goes back to GPS with the first fix. Below 20 % battery it never uses GPS.
 */
class TrackingService : LifecycleService() {
    enum class Mode { PROBE, TRACK }

    private var mode: Mode? = null
    private var dark = false
    /** Whether the current request uses GPS (for the ledger). */
    private var gps = false
    private var accountedAt = 0L
    private var startedAt = 0L
    private var lastFixAt = 0L
    private var ticker: Job? = null
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            val fixes = r.locations.mapNotNull { it.toFix() }
            if (fixes.isEmpty()) return
            lastFixAt = System.currentTimeMillis()
            if (dark && mode == Mode.TRACK) { dark = false; request() }
            lifecycleScope.launch { container.tracker.onFixes(fixes, "service:${mode?.name?.lowercase()}") }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val wanted = intent?.getStringExtra(EXTRA_MODE)?.let { runCatching { Mode.valueOf(it) }.getOrNull() }
        if (intent?.action == ACTION_STOP || wanted == null) {
            finish(intent?.getStringExtra(EXTRA_WHY) ?: "stop")
            return START_NOT_STICKY
        }
        // A probe never downgrades a trip being tracked.
        val next = if (mode == Mode.TRACK) Mode.TRACK else wanted
        if (!goForeground()) return START_NOT_STICKY
        if (next != mode) {
            account(System.currentTimeMillis())
            container.ledger.sample("service"); container.scope.launch { container.steps.sample("service") }
            if (next == Mode.PROBE) container.ledger.add(probes = 1)
            mode = next
            startedAt = System.currentTimeMillis()
            dark = false
            request()
            DiagLog.i("Service", "mode $next (${intent.getStringExtra(EXTRA_WHY)}) battery ${batteryPct()}%")
        }
        running = true
        if (ticker == null) ticker = lifecycleScope.launch { tickLoop() }
        return START_REDELIVER_INTENT
    }

    private fun goForeground(): Boolean = try {
        val n = TripNotifications.tracking(this, mode == Mode.TRACK, startedAt)
        ServiceCompat.startForeground(this, TripNotifications.ID_TRACKING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        true
    } catch (e: Exception) {
        // Android 12+ refuses a start from the background unless exempt (geofence/activity events,
        // battery optimisation off). Without location permission it throws SecurityException.
        val why = if (Build.VERSION.SDK_INT >= 31 && e is ForegroundServiceStartNotAllowedException) "background start refused" else e.javaClass.simpleName
        DiagLog.w("Service", "cannot run in the foreground: $why")
        stopSelf()
        false
    }

    @SuppressLint("MissingPermission")
    private fun request() {
        fused.removeLocationUpdates(callback)
        val lowBattery = batteryPct() in 0..19 && !charging()
        val overBudget = container.ledger.gpsMinutesToday() >= container.settings.value.gpsBudgetMin
        gps = mode == Mode.TRACK && !dark && !lowBattery && !overBudget
        if (mode == Mode.TRACK && overBudget) DiagLog.i("Service", "GPS budget spent today: Wi-Fi/cell only")
        val (priority, interval) = when {
            mode == Mode.PROBE -> Priority.PRIORITY_BALANCED_POWER_ACCURACY to 15_000L
            !gps -> Priority.PRIORITY_BALANCED_POWER_ACCURACY to 30_000L
            else -> Priority.PRIORITY_HIGH_ACCURACY to 10_000L
        }
        val req = LocationRequest.Builder(priority, interval)
            .setMinUpdateIntervalMillis(interval / 2)
            .setMaxUpdateAgeMillis(interval / 2)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            fused.requestLocationUpdates(req, callback, Looper.getMainLooper())
        } catch (e: SecurityException) {
            DiagLog.w("Service", "location permission missing: stopping")
            finish("no-permission")
        }
    }

    private suspend fun tickLoop() {
        while (true) {
            delay(60_000)
            val now = System.currentTimeMillis()
            account(now)
            val tracker = container.tracker
            tracker.onTick(now)
            val phase = tracker.state.value.phase
            when (mode) {
                Mode.PROBE -> if (phase == Phase.MOVING) {
                    account(now); mode = Mode.TRACK; request(); DiagLog.i("Service", "probe → track")
                } else if (now - startedAt > PROBE_MAX_MS) {
                    tracker.probeFoundNothing(); finish("probe-timeout"); return
                }
                Mode.TRACK -> {
                    if (phase != Phase.MOVING && now - startedAt > 2 * 60_000) { finish("not-moving"); return }
                    if (!dark && lastFixAt > 0 && now - lastFixAt > DARK_MS) {
                        dark = true; request(); DiagLog.i("Service", "no fix for ${(now - lastFixAt) / 1000}s: Wi-Fi/cell only")
                    }
                    if (now - startedAt > MAX_RUN_MS) { DiagLog.w("Service", "ran ${MAX_RUN_MS / 3_600_000} h: giving up"); finish("max-run"); return }
                }
                null -> { finish("no-mode"); return }
            }
            runCatching {
                TripNotifications.update(this, TripNotifications.tracking(this, mode == Mode.TRACK, tracker.state.value.trip?.start ?: startedAt))
            }
        }
    }

    /** Adds the time since the last call to today's GPS or Wi-Fi/cell minutes. */
    private fun account(now: Long) {
        if (mode == null) return
        val from = if (accountedAt > 0) accountedAt else startedAt
        val s = (now - from) / 1000
        if (s > 0) { if (gps) container.ledger.add(gpsS = s) else container.ledger.add(netS = s) }
        accountedAt = now
    }

    private fun finish(why: String) {
        account(System.currentTimeMillis())
        accountedAt = 0
        container.ledger.sample("service"); container.scope.launch { container.steps.sample("service") }
        if (mode != null) DiagLog.i("Service", "stop ($why) after ${(System.currentTimeMillis() - startedAt) / 1000}s")
        fused.removeLocationUpdates(callback)
        ticker?.cancel(); ticker = null
        mode = null
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        fused.removeLocationUpdates(callback)
        running = false
        super.onDestroy()
    }

    private fun batteryPct(): Int = (getSystemService(BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    private fun charging(): Boolean = (getSystemService(BATTERY_SERVICE) as BatteryManager).isCharging

    companion object {
        const val PROBE_MAX_MS = 5 * 60_000L
        const val DARK_MS = 3 * 60_000L
        const val MAX_RUN_MS = 6 * 3_600_000L
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_WHY = "why"
        private const val ACTION_STOP = "es.makensi.hdyn.STOP_TRACKING"

        @Volatile var running = false
            private set

        fun start(ctx: Context, mode: Mode, why: String) {
            if (!Permissions.canTrack(ctx)) { DiagLog.w("Service", "not started ($why): permissions missing"); return }
            val i = Intent(ctx, TrackingService::class.java).putExtra(EXTRA_MODE, mode.name).putExtra(EXTRA_WHY, why)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                DiagLog.w("Service", "start refused ($why): ${e.javaClass.simpleName}")
            }
        }

        fun stop(ctx: Context, why: String) {
            if (!running) return
            runCatching { ctx.startService(Intent(ctx, TrackingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_WHY, why)) }
        }
    }
}
