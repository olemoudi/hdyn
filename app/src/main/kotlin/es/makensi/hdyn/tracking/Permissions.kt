package es.makensi.hdyn.tracking

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import es.makensi.hdyn.core.model.Fix

object Permissions {
    private fun granted(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun fine(ctx: Context) = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
    fun background(ctx: Context) = granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    fun activity(ctx: Context) = granted(ctx, Manifest.permission.ACTIVITY_RECOGNITION)
    fun notifications(ctx: Context) = Build.VERSION.SDK_INT < 33 || granted(ctx, Manifest.permission.POST_NOTIFICATIONS)
    fun batteryExempt(ctx: Context) = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
    fun locationOn(ctx: Context) = LocationManagerCompat.isLocationEnabled(ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager)

    /** Enough to detect trips at all: precise location, all the time. */
    fun canTrack(ctx: Context) = fine(ctx) && background(ctx)
}

/** A platform location as the detector's [Fix]; positions without accuracy are not trusted. */
fun Location.toFix(): Fix? {
    if (!hasAccuracy()) return null
    return Fix(time, latitude, longitude, accuracy, if (hasSpeed()) speed else null)
}
