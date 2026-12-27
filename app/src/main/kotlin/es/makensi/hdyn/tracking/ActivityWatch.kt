package es.makensi.hdyn.tracking

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionEvent
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.diag.DiagLog

/**
 * Activity transitions (Play Services): "started walking / got in a vehicle / stopped". Costs
 * no position, dates departures to the minute and is half of telling walking from riding.
 * rwilco's lessons: re-send only when the boot changed or every 6 h (an update of Play
 * Services drops it silently); event times are elapsed-realtime and are turned into wall clock.
 */
object ActivityWatch {
    private const val PREFS = "activity_watch"
    private const val RESEND_MS = 6 * 3_600_000L

    fun pendingIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 2,
        Intent(ctx, TrackingReceiver::class.java).setAction(TrackingReceiver.ACTION_ACTIVITY),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun ensure(ctx: Context, force: Boolean = false) {
        if (!Permissions.activity(ctx)) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val boot = android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        val at = p.getLong("at", 0)
        if (!force && p.getInt("boot", -2) == boot && System.currentTimeMillis() - at in 0 until RESEND_MS) return
        val kinds = listOf(DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.IN_VEHICLE, DetectedActivity.STILL)
        val transitions = kinds.map {
            ActivityTransition.Builder().setActivityType(it).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        }
        ActivityRecognition.getClient(ctx).requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pendingIntent(ctx))
            .addOnSuccessListener {
                p.edit().putInt("boot", boot).putLong("at", System.currentTimeMillis()).remove("error").apply()
                DiagLog.i("Activity", "transitions registered")
            }
            .addOnFailureListener {
                p.edit().putString("error", it.javaClass.simpleName).apply()
                DiagLog.w("Activity", "register failed: ${it.message?.take(80)}")
            }
    }

    @SuppressLint("MissingPermission")
    fun stop(ctx: Context) {
        if (!Permissions.activity(ctx)) return
        runCatching { ActivityRecognition.getClient(ctx).removeActivityTransitionUpdates(pendingIntent(ctx)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun status(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong("at", 0)
        return (if (at == 0L) "not registered" else "registered ${(System.currentTimeMillis() - at) / 60_000} min ago") +
            (p.getString("error", null)?.let { " LAST ERROR $it" } ?: "")
    }

    fun toEvent(e: ActivityTransitionEvent): ActivityEvent? {
        val kind = when (e.activityType) {
            DetectedActivity.WALKING, DetectedActivity.ON_FOOT -> Activity.WALKING
            DetectedActivity.RUNNING -> Activity.RUNNING
            DetectedActivity.ON_BICYCLE -> Activity.ON_BICYCLE
            DetectedActivity.IN_VEHICLE -> Activity.IN_VEHICLE
            DetectedActivity.STILL -> Activity.STILL
            else -> return null
        }
        val wall = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - e.elapsedRealTimeNanos) / 1_000_000
        return ActivityEvent(wall, kind, e.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER)
    }
}
