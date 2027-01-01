package es.makensi.hdyn.core.model

import es.makensi.hdyn.core.activity.Runs
import es.makensi.hdyn.core.analysis.Paths
import es.makensi.hdyn.core.detect.TripBuilder
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.geo.TrackCodec
import es.makensi.hdyn.core.geo.TrackPoint
import es.makensi.hdyn.core.places.Places
import java.time.ZoneId

/** Every change to what HDYN knows goes through here: pure, so it is tested and replayable. */
object KnowledgeOps {
    /** A stop at an unknown spot shorter than this, followed by more travel, is part of one trip. */
    const val MERGE_GAP_MS = 12 * 60_000L
    private const val MERGE_NEAR_M = 200.0

    /**
     * Adds a finished trip: its places (learnt or matched), the stay before it, a short stop
     * folded into the previous trip, and the mode the user taught for the same way.
     */
    fun addTrip(k0: Knowledge, raw: Trip, zone: ZoneId, countStay: Boolean = true): Knowledge {
        var k = k0
        // The process died between saving a trip and saving that it had ended: the same trip comes again.
        if (k.trips.any { it.id == raw.id || (raw.start >= it.start && raw.end <= it.end) }) return k
        val prev = k.trips.maxByOrNull { it.end }
        if (prev != null && shouldMerge(k, prev, raw)) return addTrip(unlinkArrival(k, prev).let { it.copy(trips = it.trips - prev) }, merge(prev, raw), zone, countStay = false)

        val (k1, from) = Places.placeFor(k, raw.fromLat, raw.fromLon, raw.start, arrival = false)
        k = k1
        // The stay that ends with this departure, if the previous trip arrived there.
        if (countStay && prev != null && prev.toPlace == from.id && raw.start > prev.end) {
            k = k.copy(places = k.places.map { if (it.id == from.id) Places.addStay(it, prev.end, raw.start, zone) else it })
        }
        val (k2, to) = Places.placeFor(k, raw.toLat, raw.toLon, raw.end, arrival = true)
        k = k2
        var trip = raw.copy(fromPlace = from.id, toPlace = to.id)
        trip = learnMode(k, trip)
        return k.copy(trips = k.trips + trip)
    }

    private fun shouldMerge(k: Knowledge, prev: Trip, next: Trip): Boolean {
        if (next.start - prev.end !in 0..MERGE_GAP_MS) return false
        if (Geo.distanceM(prev.toLat, prev.toLon, next.fromLat, next.fromLon) > MERGE_NEAR_M) return false
        // A run stopped for a while and gone on with is one run, wherever it stopped.
        if (prev.effectiveMode == Mode.RUN && next.mode == Mode.RUN) return true
        val stopPlace = k.places.firstOrNull { it.id == prev.toPlace }
        return stopPlace == null || (!stopPlace.anchor && stopPlace.visits <= 1)
    }

    /** Undo what [prev]'s arrival taught (a visit, maybe a whole new place) before merging it away. */
    private fun unlinkArrival(k: Knowledge, prev: Trip): Knowledge {
        val p = k.places.firstOrNull { it.id == prev.toPlace } ?: return k
        if (p.anchor) return k.copy(places = k.places.map { if (it.id == p.id) it.copy(visits = maxOf(0, it.visits - 1)) else it })
        val stillUsed = k.trips.any { it !== prev && (it.fromPlace == p.id || it.toPlace == p.id) }
        return if (p.visits <= 1 && !stillUsed) k.copy(places = k.places - p)
        else k.copy(places = k.places.map { if (it.id == p.id) it.copy(visits = maxOf(0, it.visits - 1)) else it })
    }

    fun merge(a: Trip, b: Trip): Trip {
        val offset = ((b.start - a.start) / 1000).toInt()
        val gapFrom = ((a.end - a.start) / 1000).toInt()
        val joined = a.legs + Leg(Mode.WAIT, gapFrom, offset, 0) + b.legs.map { it.copy(fromS = it.fromS + offset, toS = it.toS + offset) }
        val track = TrackCodec.decode(a.track) + TrackCodec.decode(b.track).map { TrackPoint(it.lat, it.lon, it.tS + offset) }
        val (legs, vehicleReasons) = TripBuilder.classify(joined)
        val mode = TripBuilder.dominantMode(legs)
        val reasons = if (mode == Mode.WALK || mode == Mode.RUN || mode == Mode.BIKE) (a.reasons + b.reasons).distinct() else vehicleReasons
        // An errand is reached on foot (or bike): a walk next to the stop. Vehicle on both sides is a jam, a
        // red light or a platform — a place of passage, never suggested as a place.
        val onFoot = setOf(Mode.WALK, Mode.RUN, Mode.BIKE)
        val ends = listOf(a.legs.lastOrNull()?.mode, b.legs.firstOrNull()?.mode)
        // Nor is a runner's rest an errand.
        val visit = ends.any { it in onFoot } && ends.any { it != Mode.RUN }
        val stop = Stop(a.toLat, a.toLon, gapFrom, offset - gapFrom, visit)
        return a.copy(
            end = b.end, toLat = b.toLat, toLon = b.toLon, toPlace = null,
            stops = a.stops + stop + b.stops.map { it.copy(atS = it.atS + offset) },
            distanceM = a.distanceM + b.distanceM,
            track = TrackCodec.encode(track),
            legs = legs, mode = mode, reasons = reasons,
            excluded = a.excluded || b.excluded,
            run = if (mode == Mode.RUN) Runs.join(a.run, b.run, offset) else null,
            stopsS = a.stopsS + b.stopsS + if (mode == Mode.TRANSIT) 0 else offset - gapFrom,
        )
    }

    /** Trips that went the same way between the same places. */
    fun similar(k: Knowledge, t: Trip): List<Trip> {
        val cells = Paths.cells(t)
        return k.trips.filter {
            it.id != t.id && it.fromPlace == t.fromPlace && it.toPlace == t.toPlace && Paths.jaccard(Paths.cells(it), cells) >= Paths.SAME_WAY
        }
    }

    private fun learnMode(k: Knowledge, t: Trip): Trip {
        if (t.mode == Mode.WALK || t.mode == Mode.RUN || t.mode == Mode.BIKE) return t
        val taught = similar(k, t).mapNotNull { it.modeByUser }.filter { it == Mode.CAR || it == Mode.TRANSIT }
        if (taught.isEmpty()) return t
        val mode = taught.groupingBy { it }.eachCount().maxBy { it.value }.key
        if (mode == t.mode) return t
        return t.copy(mode = mode, legs = t.legs.map { if (it.mode == Mode.CAR || it.mode == Mode.TRANSIT) it.copy(mode = mode) else it }, reasons = listOf(Reason.LEARNED_FROM_ROUTE))
    }

    /** The user says how a trip was made; same-way trips the user has not labelled follow. */
    fun setUserMode(k: Knowledge, tripId: String, mode: Mode?): Knowledge {
        val t = k.trips.firstOrNull { it.id == tripId } ?: return k
        val updated = t.copy(modeByUser = mode)
        var trips = k.trips.map { if (it.id == tripId) updated else it }
        if (mode == Mode.CAR || mode == Mode.TRANSIT) {
            val same = similar(k, t).filter { it.modeByUser == null && (it.mode == Mode.CAR || it.mode == Mode.TRANSIT) }.map { it.id }.toSet()
            trips = trips.map { if (it.id in same) it.copy(mode = mode, reasons = listOf(Reason.LEARNED_FROM_ROUTE)) else it }
        }
        return k.copy(trips = trips)
    }

    fun setExcluded(k: Knowledge, tripId: String, excluded: Boolean) =
        k.copy(trips = k.trips.map { if (it.id == tripId) it.copy(excluded = excluded) else it })

    fun deleteTrip(k: Knowledge, tripId: String) = k.copy(trips = k.trips.filterNot { it.id == tripId })

    /** A user anchor: a new place, or an existing one confirmed (it stops moving and keeps its trips). */
    fun upsertAnchor(k: Knowledge, place: Place): Knowledge {
        val anchor = place.copy(anchor = true, ignored = false)
        val exists = k.places.any { it.id == place.id }
        val places = if (exists) k.places.map { if (it.id == place.id) anchor else it } else k.places + anchor
        val next = if (exists) k.nextPlaceNumber else maxOf(k.nextPlaceNumber, (place.id.removePrefix("p").toIntOrNull() ?: 0) + 1)
        return relink(k.copy(places = places, nextPlaceNumber = next))
    }

    /**
     * The same trip with another departure time: the track and the legs keep their clock times (they are
     * stored as seconds since the start, so they shift), the first point stays at the place left.
     */
    fun withStart(t: Trip, newStart: Long, uncertaintyS: Int, estimated: Boolean, byUser: Boolean): Trip {
        val shiftS = ((t.start - newStart) / 1000).toInt()
        val pts = TrackCodec.decode(t.track)
        val track = if (pts.isEmpty()) t.track else TrackCodec.encode(
            listOf(pts.first().copy(tS = 0)) + pts.drop(1).map { it.copy(tS = (it.tS + shiftS).coerceAtLeast(1)) },
        )
        val legs = t.legs.mapIndexed { i, l ->
            l.copy(fromS = if (i == 0) 0 else (l.fromS + shiftS).coerceAtLeast(0), toS = (l.toS + shiftS).coerceAtLeast(1))
        }
        return t.copy(
            start = t.start - shiftS * 1000L, // whole seconds, so the track keeps its clock times exactly
            startUncertaintyS = uncertaintyS, track = track, legs = legs,
            stops = t.stops.map { it.copy(atS = it.atS + shiftS) },
            startEstimated = estimated, startByUser = byUser,
            run = t.run?.let { it.copy(fromS = (it.fromS + shiftS).coerceAtLeast(0)) },
        )
    }

    /** The user says when they left: the trip is timed from there and counts again. */
    fun setStart(k: Knowledge, tripId: String, newStart: Long): Knowledge =
        k.copy(trips = k.trips.map { if (it.id == tripId && newStart < it.end) withStart(it, newStart, 0, estimated = false, byUser = true) else it })

    /**
     * Once, for trips stored before pace estimates (0.1.0–0.1.6): a doubtful departure is re-timed from the
     * stored track the way [TripBuilder.refineStart] does with fresh fixes.
     */
    fun refineStoredStarts(k: Knowledge): Knowledge {
        var changed = false
        val trips = k.trips.map { t ->
            if (t.startByUser || t.startEstimated || t.startUncertaintyS <= TripBuilder.REFINE_ABOVE_S) return@map t
            val pts = TrackCodec.decode(t.track)
            if (pts.size < 4) return@map t
            val fixes = pts.drop(1).map { Fix(t.start + it.tS * 1000L, it.lat, it.lon, 10f) }
            val open = es.makensi.hdyn.core.detect.OpenTrip(t.start, t.startUncertaintyS, t.fromLat, t.fromLon, seenAt = t.start - t.startUncertaintyS * 1000L)
            val (r, ok) = TripBuilder.refineStart(open, fixes)
            if (!ok) t else { changed = true; withStart(t, r.start, r.startUncertaintyS, estimated = true, byUser = false) }
        }
        return if (changed) k.copy(trips = trips) else k
    }

    /**
     * Once, for trips classified before 0.1.9, when a long drive with breaks passed for public transport: judged
     * again from their legs. What the user said, or taught for the same way, stays.
     */
    fun reclassifyVehicles(k: Knowledge): Knowledge = k.copy(trips = k.trips.map { t ->
        if (t.modeByUser != null || Reason.LEARNED_FROM_ROUTE in t.reasons || t.legs.none { it.isVehicle }) return@map t
        val (legs, reasons) = TripBuilder.classify(t.legs)
        val mode = TripBuilder.dominantMode(legs)
        if (mode == t.mode || (mode != Mode.CAR && mode != Mode.TRANSIT)) t else t.copy(legs = legs, mode = mode, reasons = reasons)
    })

    /**
     * A restore: the [backup], plus what this phone recorded after it (a new phone travels before its owner gets
     * round to restoring). Later trips go in as if they ended now, so they find the backup's places; anchors set
     * here that the backup lacks stay.
     */
    fun restore(backup: Knowledge, current: Knowledge, zone: ZoneId): Knowledge {
        var k = backup
        for (p in current.places) {
            if (!p.anchor || Places.match(k.places, p.lat, p.lon) != null) continue
            k = k.copy(places = k.places + p.copy(id = newPlaceId(k)), nextPlaceNumber = k.nextPlaceNumber + 1)
        }
        val until = backup.trips.maxOfOrNull { it.end } ?: 0L
        val ids = backup.trips.map { it.id }.toSet()
        for (t in current.trips.sortedBy { it.start }) if (t.start >= until && t.id !in ids) k = addTrip(k, t, zone)
        return k
    }

    /** "Not a place" for a spot that is no place yet: remembered as an ignored place, never suggested again. */
    fun ignoreSpot(k: Knowledge, lat: Double, lon: Double): Knowledge =
        k.copy(places = k.places + Place(id = newPlaceId(k), lat = lat, lon = lon, radiusM = 100, ignored = true), nextPlaceNumber = k.nextPlaceNumber + 1)

    fun newPlaceId(k: Knowledge): String = "p${k.nextPlaceNumber}"

    fun updatePlace(k: Knowledge, place: Place) = relink(k.copy(places = k.places.map { if (it.id == place.id) place else it }))

    /** Forget a place: its trips lose the link (an anchor removed by the user, a learnt place ignored). */
    fun removePlace(k: Knowledge, placeId: String): Knowledge = relink(
        k.copy(
            places = k.places.filterNot { it.id == placeId },
            trips = k.trips.map { t -> t.copy(fromPlace = t.fromPlace.takeIf { it != placeId }, toPlace = t.toPlace.takeIf { it != placeId }) },
        ),
    )

    /**
     * Re-matches every trip's ends to places after places changed (an anchor added over learnt
     * stays, a radius changed). Learnt places that end up with no trip and no anchor role are kept:
     * their stay history is still worth having.
     */
    fun relink(k: Knowledge): Knowledge {
        val trips = k.trips.map { t ->
            val from = Places.match(k.places, t.fromLat, t.fromLon)?.id ?: t.fromPlace?.takeIf { id -> k.places.any { it.id == id && !it.ignored } }
            val to = Places.match(k.places, t.toLat, t.toLon)?.id ?: t.toPlace?.takeIf { id -> k.places.any { it.id == id && !it.ignored } }
            t.copy(fromPlace = from, toPlace = to)
        }
        return k.copy(trips = trips)
    }
}
