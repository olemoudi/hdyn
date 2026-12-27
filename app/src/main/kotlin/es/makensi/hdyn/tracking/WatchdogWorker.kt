package es.makensi.hdyn.tracking

import es.makensi.hdyn.update.Updater
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import es.makensi.hdyn.container
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * The safety net, every 30 minutes (Doze stretches it, which is fine: a dozing phone is not
 * travelling). Re-arms what Play Services may have dropped, takes one Wi-Fi/cell position
 * (the cached one when it is fresh: free), and ends a trip whose fixes stopped.
 */
class WatchdogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        c.ledger.sample("watchdog") // already awake: the level sample costs nothing extra
        c.steps.sample("watchdog") // the step chip counted anyway: one read
        if (c.settings.value.trackingPaused || !Permissions.canTrack(applicationContext)) return Result.success()
        Fences.rearmIfStale(applicationContext)
        ActivityWatch.ensure(applicationContext)
        PassiveWatch.ensure(applicationContext)
        val fix = OneShotFix.get(applicationContext)
        if (fix != null) c.tracker.onFixes(listOf(fix), "watchdog") else DiagLog.i("Watchdog", "no position")
        c.tracker.onTick(System.currentTimeMillis())
        if (c.tracker.state.value.phase != Phase.MOVING) { // at rest only: never compete with a trip
            c.maintain()
            Updater(applicationContext).installIfReady() // one that waited for the trip to end
        }
        c.tellNewInsight()
        if (c.tracker.state.value.phase == Phase.MOVING && !TrackingService.running) {
            DiagLog.i("Watchdog", "moving without the service: starting it")
            TrackingService.start(applicationContext, "watchdog")
        }
        return Result.success()
    }

    companion object {
        const val NAME = "watchdog"
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<WatchdogWorker>(30, TimeUnit.MINUTES).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
        fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork(NAME)
    }
}

/** Boot and app update: everything registered with Play Services is gone; arm it again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        val c = ctx.container
        c.scope.launch {
            try {
                DiagLog.i("Boot", "${intent.action?.substringAfterLast('.')}: re-arming")
                c.armTracking(force = true)
            } finally {
                pending.finish()
            }
        }
    }
}
