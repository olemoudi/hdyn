package es.makensi.hdyn.tracking

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import es.makensi.hdyn.MainActivity
import es.makensi.hdyn.R
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.diag.DiagLog

object TripNotifications {
    const val ID_TRACKING = 41
    private const val ID_TRIP = 42
    private const val CH_TRACKING = "tracking"
    private const val CH_TRIPS = "trips"
    private const val ID_INSIGHT = 43
    private const val CH_INSIGHTS = "insights"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_TRACKING, ctx.getString(R.string.ch_tracking), NotificationManager.IMPORTANCE_LOW).apply {
            description = ctx.getString(R.string.ch_tracking_desc); setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_TRIPS, ctx.getString(R.string.ch_trips), NotificationManager.IMPORTANCE_LOW).apply {
            description = ctx.getString(R.string.ch_trips_desc); setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_INSIGHTS, ctx.getString(R.string.ch_insights), NotificationManager.IMPORTANCE_LOW).apply {
            description = ctx.getString(R.string.ch_insights_desc)
        })
    }

    /** [routeKey]: open that route's screen. */
    private fun open(ctx: Context, routeKey: String? = null) = PendingIntent.getActivity(
        ctx, if (routeKey == null) 0 else 1,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).apply { routeKey?.let { putExtra(MainActivity.EXTRA_ROUTE, it) } },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Android shows this while a service reads positions: only during a confirmed trip, and as late as it allows. */
    fun tracking(ctx: Context, since: Long): Notification =
        NotificationCompat.Builder(ctx, CH_TRACKING)
            .setSmallIcon(R.drawable.ic_stat_hdyn)
            .setContentTitle(ctx.getString(R.string.notif_measuring))
            .setWhen(if (since > 0) since else System.currentTimeMillis())
            .setUsesChronometer(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open(ctx))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()

    fun update(ctx: Context, n: Notification) {
        if (!canPost(ctx)) return
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(ID_TRACKING, n)
    }

    fun ended(ctx: Context, t: Trip) {
        if (!canPost(ctx)) { DiagLog.i("Notify", "trip notification suppressed: no permission"); return }
        val min = (t.durationS + 30) / 60
        val mode = ctx.getString(modeLabel(t.effectiveMode))
        val n = NotificationCompat.Builder(ctx, CH_TRIPS)
            .setSmallIcon(R.drawable.ic_stat_hdyn)
            .setContentTitle(ctx.resources.getQuantityString(R.plurals.notif_trip_minutes, min, min, mode))
            .setContentText(ctx.getString(R.string.notif_trip_text))
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(open(ctx))
            .build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(ID_TRIP, n)
    }

    /** One silent "did you notice?" with what HDYN just found. False when it could not be posted. */
    fun insight(ctx: Context, title: String, body: String, routeKey: String): Boolean {
        if (!canPost(ctx)) return false
        val n = NotificationCompat.Builder(ctx, CH_INSIGHTS)
            .setSmallIcon(R.drawable.ic_stat_hdyn)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(ctx.getString(R.string.notif_insight_sub))
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(open(ctx, routeKey))
            .build()
        @Suppress("MissingPermission")
        NotificationManagerCompat.from(ctx).notify(ID_INSIGHT, n)
        return true
    }

    private fun canPost(ctx: Context) =
        android.os.Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun modeLabel(m: Mode): Int = when (m) {
        Mode.WALK -> R.string.mode_walk
        Mode.BIKE -> R.string.mode_bike
        Mode.RUN -> R.string.mode_run
        Mode.CAR, Mode.VEHICLE -> R.string.mode_car
        Mode.TRANSIT -> R.string.mode_transit
        Mode.WAIT -> R.string.mode_wait
    }
}
