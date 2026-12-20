package es.makensi.hdyn.ui.places

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

data class FoundPlace(val label: String, val detail: String?, val lat: Double, val lon: Double)

/** "No such address" and "could not look" are different sentences (rwilco 0.132.0). */
sealed interface SearchOutcome {
    data class Found(val places: List<FoundPlace>) : SearchOutcome
    data object Unavailable : SearchOutcome
}

/**
 * An address typed by the user → points, through the platform geocoder (rwilco's `PlaceSearch`).
 * Only on an explicit search inside the opted-in map; what is sent is the typed text, never a position.
 * The log gets the outcome and a count, never the query.
 */
suspend fun searchPlaces(context: Context, query: String, limit: Int = 5): SearchOutcome {
    val text = query.trim()
    if (text.isEmpty()) return SearchOutcome.Found(emptyList())
    if (withContext(Dispatchers.IO) { !Geocoder.isPresent() }) return SearchOutcome.Unavailable.also { DiagLog.i("Places", "search: no geocoder") }
    val geocoder = Geocoder(context, Locale.getDefault())
    val addresses: List<Address>? = withTimeoutOrNull(10_000) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            suspendCancellableCoroutine { k ->
                geocoder.getFromLocationName(text, limit, object : Geocoder.GeocodeListener {
                    override fun onGeocode(results: MutableList<Address>) { if (k.isActive) k.resume(results) }
                    override fun onError(errorMessage: String?) { if (k.isActive) k.resume(null) }
                })
            }
        } else {
            withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                runCatching { geocoder.getFromLocationName(text, limit).orEmpty() }.getOrNull()
            }
        }
    }
    val found = addresses?.mapNotNull { it.toFound() }
    DiagLog.i("Places", "search: ${found?.size ?: "no answer"}")
    // A geocoder with no connection tends to say "nothing" rather than fail.
    return if (found == null || (found.isEmpty() && !Connectivity.online(context))) SearchOutcome.Unavailable else SearchOutcome.Found(found)
}

private fun Address.toFound(): FoundPlace? {
    if (!hasLatitude() || !hasLongitude()) return null
    val line = getAddressLine(0)
    val label = line?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() } ?: featureName ?: locality ?: return null
    val detail = line?.substringAfter(',', "")?.trim()?.takeIf { it.isNotEmpty() }
        ?: listOfNotNull(locality, countryName).joinToString(", ").takeIf { it.isNotEmpty() }
    return FoundPlace(label, detail, latitude, longitude)
}

private object Connectivity {
    fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return@runCatching true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)
}
