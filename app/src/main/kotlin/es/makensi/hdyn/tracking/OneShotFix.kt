package es.makensi.hdyn.tracking

import android.annotation.SuppressLint
import android.content.Context
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import es.makensi.hdyn.core.model.Fix
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * One position, as cheaply as it can be had: the cached one if it is fresh and decent (free),
 * otherwise one Wi-Fi/cell fix. GPS only when [allowGps] (the user just opened the app) and
 * Wi-Fi/cell gave nothing (Wi-Fi off, countryside). For the watchdog and the app being opened.
 */
object OneShotFix {
    @SuppressLint("MissingPermission")
    suspend fun get(ctx: Context, allowGps: Boolean = false, maxCacheAgeMs: Long = 10 * 60_000L, maxUpdateAgeMs: Long = 5 * 60_000L): Fix? {
        if (!Permissions.fine(ctx)) return null
        val fused = LocationServices.getFusedLocationProviderClient(ctx)
        val cached = withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { k -> fused.lastLocation.addOnCompleteListener { k.resume(if (it.isSuccessful) it.result else null) } }
        }
        cached?.toFix()?.takeIf { System.currentTimeMillis() - it.t < maxCacheAgeMs && it.accM <= 100 }?.let { return it }
        return current(ctx, Priority.PRIORITY_BALANCED_POWER_ACCURACY, maxUpdateAgeMs)
            ?: if (allowGps) current(ctx, Priority.PRIORITY_HIGH_ACCURACY, maxUpdateAgeMs) else null
    }

    @SuppressLint("MissingPermission")
    private suspend fun current(ctx: Context, priority: Int, maxUpdateAgeMs: Long): Fix? {
        val fused = LocationServices.getFusedLocationProviderClient(ctx)
        val cts = CancellationTokenSource()
        val req = CurrentLocationRequest.Builder()
            .setPriority(priority)
            .setDurationMillis(10_000)
            .setMaxUpdateAgeMillis(maxUpdateAgeMs)
            .build()
        return withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine { k ->
                fused.getCurrentLocation(req, cts.token).addOnCompleteListener { t -> k.resume(if (t.isSuccessful) t.result?.toFix() else null) }
                k.invokeOnCancellation { cts.cancel() }
            }
        }
    }
}
