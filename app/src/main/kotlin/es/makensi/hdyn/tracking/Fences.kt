package es.makensi.hdyn.tracking

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.diag.DiagLog

/**
 * One geofence: around the stay the phone is at, exit only. Free to keep (Play Services
 * evaluates it with the positions the phone takes anyway) and the cheapest reliable "you
 * left". Lessons from rwilco: no initial trigger, a fingerprint so it is not torn down and
 * re-added on every process start (a gap where an exit is missed), re-armed from boot and
 * the watchdog because Play Services drops fences on updates and when location is off.
 */
object Fences {
    const val RADIUS_M = 150f
    private const val ID = "stay"
    private const val PREFS = "fences"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pendingIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 1,
        Intent(ctx, TrackingReceiver::class.java).setAction(TrackingReceiver.ACTION_GEOFENCE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun armStay(ctx: Context, lat: Double, lon: Double, force: Boolean = false) {
        if (!Permissions.canTrack(ctx)) return
        val p = prefs(ctx)
        val oldLat = p.getFloat("lat", Float.NaN).toDouble()
        val oldLon = p.getFloat("lon", Float.NaN).toDouble()
        val bootCount = android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        if (!force && !oldLat.isNaN() && Geo.distanceM(oldLat, oldLon, lat, lon) < 25 && p.getInt("boot", -2) == bootCount) return
        val fence = Geofence.Builder()
            .setRequestId(ID)
            .setCircularRegion(lat, lon, RADIUS_M)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .setNotificationResponsiveness(60_000)
            .build()
        val req = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(fence).build()
        val client = LocationServices.getGeofencingClient(ctx)
        // Same id replaces the old fence atomically: no remove-then-add gap.
        client.addGeofences(req, pendingIntent(ctx))
            .addOnSuccessListener {
                p.edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).putInt("boot", bootCount)
                    .putLong("at", System.currentTimeMillis()).remove("error").apply()
                DiagLog.i("Fences", "stay fence armed r=${RADIUS_M.toInt()}m")
            }
            .addOnFailureListener {
                p.edit().putString("error", it.javaClass.simpleName + ":" + (it.message?.take(60) ?: "")).apply()
                DiagLog.w("Fences", "arm failed: ${it.message?.take(80)}")
            }
    }

    /** Re-arms the last fence if it may have been lost (watchdog, boot). */
    fun rearm(ctx: Context) {
        val p = prefs(ctx)
        val lat = p.getFloat("lat", Float.NaN)
        if (lat.isNaN()) return
        armStay(ctx, lat.toDouble(), p.getFloat("lon", 0f).toDouble(), force = true)
    }

    /** The watchdog's re-arm: at most every 6 h, or when the last attempt failed. */
    fun rearmIfStale(ctx: Context) {
        val p = prefs(ctx)
        if (p.getString("error", null) == null && System.currentTimeMillis() - p.getLong("at", 0) in 0 until 6 * 3_600_000L) return
        rearm(ctx)
    }

    fun clear(ctx: Context) {
        runCatching { LocationServices.getGeofencingClient(ctx).removeGeofences(listOf(ID)) }
        prefs(ctx).edit().clear().apply()
    }

    /** For diagnostics: when it was armed and the last error. */
    fun status(ctx: Context): String {
        val p = prefs(ctx)
        val at = p.getLong("at", 0)
        val age = if (at == 0L) "never" else "${(System.currentTimeMillis() - at) / 60_000} min ago"
        return "armed $age" + (p.getString("error", null)?.let { " LAST ERROR $it" } ?: "")
    }
}
