package es.makensi.hdyn.core.places

import es.makensi.hdyn.core.analysis.SavedView
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind

/** Joins the places that are the same one ([Places.same]) with all their history: visits, hours, trips and trials. */
object PlaceMerge {
    /** [renamed]: the ids that are gone → the place each is part of now, for what is kept outside the knowledge. */
    data class Merged(val knowledge: Knowledge, val renamed: Map<String, String>)

    /**
     * [saved]: the place the user has just saved; its name, kind and position win. [isNew]: it had no record before,
     * so an older one keeps its id. The same object when there is nothing to join.
     */
    fun merge(k: Knowledge, saved: String? = null, isNew: Boolean = false): Merged {
        var places = k.places
        val renamed = LinkedHashMap<String, String>()
        var latest = saved
        while (true) {
            val (a, b) = closest(places) ?: break
            val user = latest?.let { id -> listOf(a, b).firstOrNull { it.id == id } }
            // Whose name and position stay, and whose id.
            val first = user ?: listOf(a, b).sortedWith(RANK).first()
            val other = if (first === a) b else a
            val id = if (user != null && isNew && user.id == saved) other.id else first.id
            val gone = if (id == first.id) other.id else first.id
            val one = join(first, other).copy(id = id)
            places = places.mapNotNull { if (it.id == id) one else if (it.id == gone) null else it }
            for ((old, now) in renamed.toMap()) if (now == gone) renamed[old] = id
            renamed[gone] = id
            if (latest == gone) latest = id
        }
        if (renamed.isEmpty()) return Merged(k, renamed)
        fun now(p: String) = renamed[p] ?: p
        return Merged(
            k.copy(
                places = places,
                trips = k.trips.map { t ->
                    if (t.fromPlace in renamed || t.toPlace in renamed) t.copy(fromPlace = t.fromPlace?.let(::now), toPlace = t.toPlace?.let(::now)) else t
                },
                // Between a place and itself there is nothing to try.
                trials = k.trials.map { it.copy(from = now(it.from), to = now(it.to)) }.filter { it.from != it.to },
            ),
            renamed,
        )
    }

    private fun closest(places: List<Place>): Pair<Place, Place>? {
        var best: Pair<Place, Place>? = null
        var bestM = Double.MAX_VALUE
        for (i in places.indices) for (j in i + 1 until places.size) {
            val a = places[i]; val b = places[j]
            // Most are far apart: no trigonometry for them (~0.01° is over 800 m of latitude).
            if (kotlin.math.abs(a.lat - b.lat) > 0.01 || !Places.same(a, b)) continue
            val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
            if (d < bestM) { bestM = d; best = a to b }
        }
        return best
    }

    /** What the user set, then what has a name, then the most visited, then the oldest. */
    private val RANK = compareByDescending<Place> { it.anchor }.thenByDescending { !it.name.isNullOrBlank() }
        .thenByDescending { it.visits }.thenBy { it.firstSeen }

    private fun join(first: Place, other: Place): Place {
        // Two learnt centres meet by their visits; a place the user set does not move.
        val w = if (first.anchor) 0.0 else (other.visits + 1.0) / (first.visits + other.visits + 2.0)
        val hours = if (first.hourOfWeek.isEmpty()) other.hourOfWeek else first.hourOfWeek.mapIndexed { i, m -> minOf(Places.HOUR_CAP_MIN, m + (other.hourOfWeek.getOrNull(i) ?: 0)) }
        return first.copy(
            lat = first.lat + (other.lat - first.lat) * w, lon = first.lon + (other.lon - first.lon) * w,
            name = first.name?.takeIf { it.isNotBlank() } ?: other.name,
            kind = if (first.kind != PlaceKind.OTHER) first.kind else other.kind,
            anchor = first.anchor || other.anchor,
            visits = first.visits + other.visits, stayMinutes = first.stayMinutes + other.stayMinutes,
            firstSeen = listOf(first.firstSeen, other.firstSeen).filter { it > 0 }.minOrNull() ?: 0,
            lastSeen = maxOf(first.lastSeen, other.lastSeen), hourOfWeek = hours,
        )
    }

    private val ID = Regex("""\bp\d+\b""")

    /** A route key or an insight id ("faster:p1>p2:…") with the places' ids of now. */
    fun rename(key: String, renamed: Map<String, String>): String = ID.replace(key) { renamed[it.value] ?: it.value }

    fun rename(v: SavedView, renamed: Map<String, String>): SavedView =
        v.copy(view = v.view.copy(place = v.view.place?.let { renamed[it] ?: it }, other = v.view.other?.let { renamed[it] ?: it }))
}
