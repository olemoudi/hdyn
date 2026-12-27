package es.makensi.hdyn.core.store

import es.makensi.hdyn.core.geo.Simplify
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.Trip
import es.makensi.hdyn.core.places.Places
import java.time.Instant
import java.time.ZoneId

/**
 * Keeps the knowledge file small for years. Every trip is kept (times, places, mode, legs, distance: what
 * the summaries and the history need), but its track thins with age — the route analysis compares ~250 m
 * cells, so 40 m and then 100 m lose nothing it uses — and after [TRACKLESS_YEARS_BACK] calendar years it
 * goes; routes only look at the last [es.makensi.hdyn.core.analysis.Routes.HORIZON_DAYS] anyway. After the
 * first [FINE_DAYS], the stages follow calendar years, so a closed year's backup archive changes only at New
 * Year ([BackupSplit]). Learnt places seen once long
 * ago are forgotten (their trips keep their times, without the place). Anchors, places the user marked as not
 * a place, and places visited again are never touched. Idempotent, and cheap when nothing is due.
 */
object Retention {
    private const val DAY = 86_400_000L
    /** Tracks as recorded (~12 m) for this long. */
    const val FINE_DAYS = 60
    /** Tolerance of level 1 (this year and last) and level 2 (from [COARSE_YEARS_BACK] calendar years back). */
    val TOLERANCE_M = doubleArrayOf(0.0, 40.0, 100.0)
    const val COARSE_YEARS_BACK = 2
    const val TRACKLESS_YEARS_BACK = 4
    const val TRACKLESS = 3
    const val FORGET_ONCE_SEEN_AFTER_DAYS = 180
    /** Beyond this many learnt places, the least visited and longest unseen go first. */
    const val MAX_LEARNT_PLACES = 400

    fun compact(k: Knowledge, now: Long, zone: ZoneId): Knowledge {
        var changed = false
        val year = Instant.ofEpochMilli(now).atZone(zone).year
        val trips = k.trips.map { t ->
            val due = levelDue(t, now, year, zone)
            if (due <= t.detail) t else { changed = true; thin(t, due) }
        }
        val forget = placesToForget(k.places, now)
        if (forget.isNotEmpty()) changed = true
        if (!changed) return k
        return k.copy(
            places = k.places.filterNot { it.id in forget },
            trips = if (forget.isEmpty()) trips else trips.map { t ->
                if (t.fromPlace in forget || t.toPlace in forget) {
                    t.copy(fromPlace = t.fromPlace.takeIf { it !in forget }, toPlace = t.toPlace.takeIf { it !in forget })
                } else t
            },
        )
    }

    /** 0 = as recorded, 1 and 2 = thinned, [TRACKLESS] = no track. */
    fun levelDue(t: Trip, now: Long, currentYear: Int, zone: ZoneId): Int {
        if ((now - t.end) / DAY < FINE_DAYS) return 0
        val back = currentYear - Instant.ofEpochMilli(t.start).atZone(zone).year
        return when {
            back >= TRACKLESS_YEARS_BACK -> TRACKLESS
            back >= COARSE_YEARS_BACK -> 2
            else -> 1
        }
    }

    private fun thin(t: Trip, level: Int): Trip {
        if (level >= TRACKLESS) return t.copy(track = "", detail = TRACKLESS)
        val pts = TrackCodec.decode(t.track)
        return t.copy(track = TrackCodec.encode(Simplify.douglasPeucker(pts, TOLERANCE_M[level])), detail = level)
    }

    /** What a year of trips has taken so far in a file of [bytes]; null while there is under a month to judge by. */
    fun bytesPerYear(k: Knowledge, bytes: Long): Long? {
        val first = k.trips.minOfOrNull { it.start } ?: return null
        val days = (k.trips.maxOf { it.end } - first) / DAY
        return if (days < 30) null else bytes * 365 / days
    }

    fun placesToForget(places: List<Place>, now: Long): Set<String> {
        val learnt = places.filter { !it.anchor && !it.ignored }
        val stale = learnt.filter { !Places.isKnown(it) && now - it.lastSeen > FORGET_ONCE_SEEN_AFTER_DAYS * DAY }.map { it.id }.toMutableSet()
        val left = learnt.filter { it.id !in stale }
        if (left.size > MAX_LEARNT_PLACES) {
            stale += left.sortedWith(compareBy<Place> { it.visits }.thenBy { it.lastSeen }).take(left.size - MAX_LEARNT_PLACES).map { it.id }
        }
        return stale
    }
}
