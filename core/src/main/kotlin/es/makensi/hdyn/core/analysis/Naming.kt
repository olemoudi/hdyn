package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.places.Places
import java.time.Instant
import java.time.ZoneId

/** Somewhere without a name the user keeps going to: a learnt place, or a spot of short stops. */
data class Unnamed(val place: Place?, val spot: Spot?, val timeS: Long, val visits: Int, val near: Near?) {
    val id: String get() = "name:" + (place?.id ?: spot!!.key)
    val lat: Double get() = place?.lat ?: spot!!.lat
    val lon: Double get() = place?.lon ?: spot!!.lon
}

/**
 * "Name this place?": where the user goes again and again, by the time spent and the times gone in the last
 * [WINDOW_DAYS]. Once is not a habit: it takes [MIN_DAYS] different days. Asked for on Places, never notified, so it
 * asks for much less than [Insights.SUGGEST_VISITS].
 */
object Naming {
    const val WINDOW_DAYS = 90
    const val MIN_DAYS = 2
    /** Going somewhere counts as this much time there, or the bakery would never show up behind an office. */
    private const val VISIT_WORTH_S = 1800L

    fun suggestions(k: Knowledge, zone: ZoneId, now: Long, dismissed: Set<String> = emptySet(), currentPlace: String? = null): List<Unnamed> {
        val since = now - WINDOW_DAYS * 86_400_000L
        fun day(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val stays = PlaceTime.stays(k, now, currentPlace, since).filter { it.end > since }.groupBy { it.placeId }
        val arrivals = k.trips.filter { it.end > since && it.toPlace != null }.groupBy { it.toPlace!! }
        val places = k.places.filter { !it.anchor && !it.ignored && it.name.isNullOrBlank() && Places.isKnown(it) }.mapNotNull { p ->
            val came = arrivals[p.id].orEmpty()
            if (came.map { day(it.end) }.distinct().size < MIN_DAYS) return@mapNotNull null
            Unnamed(p, null, stays[p.id].orEmpty().sumOf { it.durationS }, came.size, Insights.nearestAnchor(k.places, p.lat, p.lon, p.id))
        }
        val spots = Spots.frequent(k, zone, now).map { Unnamed(null, it, it.medianStayS.toLong() * it.visits, it.visits, Insights.nearestAnchor(k.places, it.lat, it.lon)) }
        return (places + spots).filter { it.id !in dismissed }.sortedByDescending { it.timeS + it.visits * VISIT_WORTH_S }
    }
}
