package es.makensi.hdyn.tracking

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import es.makensi.hdyn.container
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.diag.DiagLog
import java.util.concurrent.TimeUnit

/**
 * "Did it leave?" without a sound: something said "moving", so take up to three single Wi-Fi/cell positions
 * over the next minutes. No foreground service, so no notification, and far fewer readings than the 5 minutes of
 * continuous ones it replaced (0.1.7). A departure is dated backwards anyway, so noticing it a minute
 * later does not change a trip's duration. The geofence exit remains the main signal.
 */
class QuietCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val tracker = c.tracker
        val last = inputData.getBoolean(KEY_LAST, false)
        if (c.settings.value.trackingPaused || !Permissions.canTrack(applicationContext) || tracker.state.value.phase == Phase.MOVING) return Result.success()
        val fix = OneShotFix.get(applicationContext, maxCacheAgeMs = FRESH_MS, maxUpdateAgeMs = FRESH_MS)
        c.ledger.add(netS = FIX_COST_S)
        if (fix != null) tracker.onFixes(listOf(fix), "quiet-check") else DiagLog.i("Check", "no position")
        if (last && tracker.state.value.phase != Phase.MOVING) tracker.probeFoundNothing()
        return Result.success()
    }

    companion object {
        private const val KEY_LAST = "last"
        private const val FRESH_MS = 15_000L
        private const val FIX_COST_S = 10L
        private val DELAYS_S = listOf(30L, 120L, 300L)
        private const val GOES_ON = "quiet-check-goes-on"
        /** Pacing about the house stops sooner than this; someone who left is still walking. */
        private const val GOES_ON_S = 180L

        /** One position if the walking lasts ([stoodStill] calls it off): for when the usual checks have backed off. */
        fun ifItGoesOn(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<QuietCheckWorker>().setInitialDelay(GOES_ON_S, TimeUnit.SECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(GOES_ON, ExistingWorkPolicy.KEEP, req)
        }

        fun stoodStill(ctx: Context) { WorkManager.getInstance(ctx).cancelUniqueWork(GOES_ON) }

        /**
         * [strong] (a vehicle, the geofence) starts the checks over. Walking joins the ones under way, so pacing
         * about the house cannot keep them going: they end, and count for the back-off.
         */
        fun start(ctx: Context, why: String, strong: Boolean) {
            DiagLog.i("Check", "quiet checks ($why)")
            ctx.container.ledger.add(probes = 1)
            val wm = WorkManager.getInstance(ctx)
            DELAYS_S.forEachIndexed { i, s ->
                val req = OneTimeWorkRequestBuilder<QuietCheckWorker>()
                    .setInitialDelay(s, TimeUnit.SECONDS)
                    .setInputData(workDataOf(KEY_LAST to (i == DELAYS_S.lastIndex)))
                    .build()
                wm.enqueueUniqueWork("quiet-check-$i", if (strong) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
            }
        }
    }
}
