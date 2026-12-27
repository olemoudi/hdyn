package es.makensi.hdyn.tracking

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import es.makensi.hdyn.diag.DiagLog

/**
 * Positions other apps and Google's services ask for anyway, delivered to HDYN too (PRIORITY_PASSIVE: HDYN
 * never turns on a radio for them, so they cost no battery), batched so the phone is woken at most every
 * [MAX_DELAY_MS]. At rest they narrow "last seen at home" from the watchdog's ~30 min to however often the
 * phone locates itself, which is what dates a late-noticed departure. Re-sent like [ActivityWatch].
 */
object PassiveWatch {
    private const val PREFS = "passive_watch"
    private const val RESEND_MS = 6 * 3_600_000L
    private const val INTERVAL_MS = 5 * 60_000L
    private const val MAX_DELAY_MS = 10 * 60_000L

    fun pendingIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 3,
        Intent(ctx, TrackingReceiver::class.java).setAction(TrackingReceiver.ACTION_PASSIVE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun ensure(ctx: Context, force: Boolean = false) {
        if (!Permissions.canTrack(ctx)) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val boot = android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        if (!force && p.getInt("boot", -2) == boot && System.currentTimeMillis() - p.getLong("at", 0) in 0 until RESEND_MS) return
        val req = LocationRequest.Builder(Priority.PRIORITY_PASSIVE, INTERVAL_MS)
            .setMinUpdateIntervalMillis(INTERVAL_MS / 2)
            .setMaxUpdateDelayMillis(MAX_DELAY_MS)
            .build()
        LocationServices.getFusedLocationProviderClient(ctx).requestLocationUpdates(req, pendingIntent(ctx))
            .addOnSuccessListener {
                p.edit().putInt("boot", boot).putLong("at", System.currentTimeMillis()).remove("error").apply()
                DiagLog.i("Passive", "registered")
            }
            .addOnFailureListener {
                p.edit().putString("error", it.javaClass.simpleName).apply()
                DiagLog.w("Passive", "register failed: ${it.message?.take(80)}")
            }
    }

    fun stop(ctx: Context) {
        runCatching { LocationServices.getFusedLocationProviderClient(ctx).removeLocationUpdates(pendingIntent(ctx)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun received(ctx: Context, n: Int) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = java.time.LocalDate.now().toString()
        val count = if (p.getString("day", null) == today) p.getInt("count", 0) else 0
        p.edit().putString("day", today).putInt("count", count + n).putLong("last", System.currentTimeMillis()).apply()
    }

    fun status(ctx: Context): String {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val at = p.getLong("at", 0)
        val today = java.time.LocalDate.now().toString()
        return (if (at == 0L) "not registered" else "registered ${(now - at) / 60_000} min ago") +
            " today=${if (p.getString("day", null) == today) p.getInt("count", 0) else 0}" +
            " last=${p.getLong("last", 0).takeIf { it > 0 }?.let { "${(now - it) / 60_000} min ago" } ?: "-"}" +
            (p.getString("error", null)?.let { " LAST ERROR $it" } ?: "")
    }
}
