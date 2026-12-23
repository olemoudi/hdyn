package es.makensi.hdyn.tracking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import es.makensi.hdyn.container
import es.makensi.hdyn.core.detect.Phase
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Geofence exits and activity transitions: both may start the service (Android exempts them). */
class TrackingReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val pending = goAsync()
        val c = ctx.container
        c.scope.launch {
            try {
                withTimeoutOrNull(8_000) {
                    when (intent.action) {
                        ACTION_GEOFENCE -> geofence(ctx, intent)
                        ACTION_ACTIVITY -> activity(ctx, intent)
                        ACTION_PASSIVE -> passive(ctx, intent)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun geofence(ctx: Context, intent: Intent) {
        val ev = GeofencingEvent.fromIntent(intent) ?: return
        if (ev.hasError()) { DiagLog.w("Fences", "event error ${ev.errorCode}"); return }
        val fix = ev.triggeringLocation?.toFix()
        DiagLog.i("Fences", "transition ${ev.geofenceTransition} acc=${fix?.accM?.toInt()}")
        if (ev.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT) {
            // The exit's own position usually settles it, and starts the service while Android still allows it.
            val tracker = ctx.container.tracker
            fix?.let { tracker.onFixes(listOf(it), "geofence") }
            if (tracker.state.value.phase != Phase.MOVING) QuietCheckWorker.start(ctx, "geofence-exit", strong = true)
        } else {
            fix?.let { ctx.container.tracker.onFixes(listOf(it), "geofence") }
        }
    }

    private suspend fun activity(ctx: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val events = result.transitionEvents.mapNotNull(ActivityWatch::toEvent)
        if (events.isEmpty()) return
        DiagLog.i("Activity", events.joinToString { "${it.activity}${if (it.enter) "+" else "-"}" })
        ctx.container.tracker.onActivity(events)
    }

    /** Other apps' positions: free. While the service tracks, its own fixes already flow; these would repeat them. */
    private suspend fun passive(ctx: Context, intent: Intent) {
        val result = com.google.android.gms.location.LocationResult.extractResult(intent) ?: return
        val fixes = result.locations.mapNotNull { it.toFix() }
        if (fixes.isEmpty()) return
        PassiveWatch.received(ctx, fixes.size)
        if (TrackingService.running) return
        ctx.container.tracker.onPassive(fixes)
    }

    companion object {
        const val ACTION_PASSIVE = "es.makensi.hdyn.PASSIVE"
        const val ACTION_GEOFENCE = "es.makensi.hdyn.GEOFENCE"
        const val ACTION_ACTIVITY = "es.makensi.hdyn.ACTIVITY"
    }
}
