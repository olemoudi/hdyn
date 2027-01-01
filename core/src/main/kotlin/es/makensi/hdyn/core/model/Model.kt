package es.makensi.hdyn.core.model

import es.makensi.hdyn.core.store.DegreesSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One position from the phone. [t] epoch ms; [accM] horizontal accuracy (68 %); [speedMps] if the provider gave one. */
@Serializable
data class Fix(
    val t: Long,
    val lat: Double,
    val lon: Double,
    val accM: Float,
    val speedMps: Float? = null,
)

/** What Android's activity recognition said (transition API, enter events only matter). */
@Serializable
enum class Activity { STILL, WALKING, RUNNING, ON_BICYCLE, IN_VEHICLE }

@Serializable
data class ActivityEvent(val t: Long, val activity: Activity, val enter: Boolean = true)

/** How a trip, or a leg of it, was travelled. Serial names are frozen: they are on disk and in backups. */
@Serializable
enum class Mode {
    @SerialName("walk") WALK,
    @SerialName("bike") BIKE,
    /** Since 0.1.14; a run used to be a walk, or a vehicle when quick. */
    @SerialName("run") RUN,
    @SerialName("car") CAR,
    @SerialName("transit") TRANSIT,
    /** A vehicle leg not yet told apart (only inside the classifier). */
    @SerialName("vehicle") VEHICLE,
    /** Standing still between legs: waiting for the bus, at a platform. */
    @SerialName("wait") WAIT,
}

@Serializable
data class Leg(
    val mode: Mode,
    /** Seconds since the trip's start. */
    val fromS: Int,
    val toS: Int,
    val distanceM: Int,
    /** Seconds of the leg crossed without fixes at vehicle speed (tunnels). */
    val gapS: Int = 0,
    /** Stops of the vehicle with transit-stop data around them, and how many were at a stop. */
    val stopsKnown: Int = 0,
    val stopsNear: Int = 0,
) {
    val durationS: Int get() = toS - fromS
    val onFoot: Boolean get() = mode == Mode.WALK || mode == Mode.RUN
    val isVehicle: Boolean get() = mode == Mode.VEHICLE || mode == Mode.CAR || mode == Mode.TRANSIT
}

/** Why the classifier chose a mode, shown to the user ("why do you think it was the bus?"). Frozen names. */
@Serializable
enum class Reason {
    @SerialName("speed_walk") WALK_SPEED,
    @SerialName("speed_bike") BIKE_SPEED,
    @SerialName("speed_run") RUN_SPEED,
    @SerialName("activity_run") ACTIVITY_RUN,
    @SerialName("activity_vehicle") ACTIVITY_VEHICLE,
    @SerialName("activity_bike") ACTIVITY_BIKE,
    @SerialName("waited_before_vehicle") WAITED_BEFORE_VEHICLE,
    @SerialName("underground_gaps") UNDERGROUND_GAPS,
    @SerialName("transfer") TRANSFER,
    @SerialName("long_walk_to_vehicle") LONG_WALK_TO_VEHICLE,
    @SerialName("vehicle_from_door") VEHICLE_FROM_DOOR,
    @SerialName("stops_at_transit") STOPS_AT_TRANSIT,
    @SerialName("stops_off_transit") STOPS_OFF_TRANSIT,
    @SerialName("learned_from_route") LEARNED_FROM_ROUTE,
}

/**
 * A short stop in the middle of a trip (shorter than [KnowledgeOps.MERGE_GAP_MS] at a spot that was no place
 * yet, so the two halves were joined). Kept so a spot visited often, even briefly, can be found.
 */
@Serializable
data class Stop(
    @Serializable(with = DegreesSerializer::class) val lat: Double,
    @Serializable(with = DegreesSerializer::class) val lon: Double,
    /** Seconds since the trip's start. */
    val atS: Int,
    val durationS: Int,
    /** Walked or cycled to or from it (an errand), as opposed to sitting in a vehicle (a jam, a platform). */
    val visit: Boolean,
)

/**
 * The running part of a trip, measured on its fixes when it ended: the track kept is simplified by shape, so on a
 * straight street it no longer knows the pace. A few numbers a run, kept for good.
 */
@Serializable
data class RunInfo(
    /** Seconds since the trip's start. */
    val fromS: Int,
    val durationS: Int,
    val distanceM: Int,
    /** Seconds on the move each whole kilometre took, in order; empty when two halves were joined. */
    val splits: List<Int> = emptyList(),
    /** Fastest seconds over each of [es.makensi.hdyn.core.activity.Runs.DISTANCES] (metres) it was long enough for. */
    val best: Map<Int, Int> = emptyMap(),
    /** Seconds of [durationS] standing still (lights, a drink): the pace and [splits] leave them out, [best] does not. */
    val pausedS: Int = 0,
) {
    val movingS: Int get() = (durationS - pausedS).coerceAtLeast(0)
}

@Serializable
data class Trip(
    val id: String,
    /** Epoch ms. */
    val start: Long,
    val end: Long,
    /** How sure the start is: the phone may have noticed the departure late (seconds). */
    val startUncertaintyS: Int = 0,
    @Serializable(with = DegreesSerializer::class) val fromLat: Double,
    @Serializable(with = DegreesSerializer::class) val fromLon: Double,
    @Serializable(with = DegreesSerializer::class) val toLat: Double,
    @Serializable(with = DegreesSerializer::class) val toLon: Double,
    val fromPlace: String? = null,
    val toPlace: String? = null,
    val distanceM: Int,
    /** [es.makensi.hdyn.core.geo.TrackCodec] text of the simplified track. */
    val track: String,
    val legs: List<Leg>,
    val mode: Mode,
    val reasons: List<Reason> = emptyList(),
    /** What the user said it was; beats [mode] everywhere. */
    val modeByUser: Mode? = null,
    /** The user threw it out of the statistics (a detour, a mistake). */
    val excluded: Boolean = false,
    /** Minutes stopped at an unknown spot in the middle (merged short stays). */
    val stopsS: Int = 0,
    /** How much [track] was thinned with age: 0 as recorded (~12 m), then see [es.makensi.hdyn.core.store.Retention]. */
    val detail: Int = 0,
    /** Where the merged short stops were ([Stop]). */
    val stops: List<Stop> = emptyList(),
    /** The unseen first stretch was timed from its distance and the speed measured right after it. */
    val startEstimated: Boolean = false,
    /** The user said when they left ([startUncertaintyS] is then 0). */
    val startByUser: Boolean = false,
    val run: RunInfo? = null,
) {
    val durationS: Int get() = ((end - start) / 1000).toInt()
    val effectiveMode: Mode get() = modeByUser ?: mode

    /** For the log, no places: why this mode, and the legs (minutes, km, s without position, halts at stops/known). */
    fun shape(): String = "why=${reasons.joinToString("+")} legs=" + legs.take(20).joinToString(" ") {
        "${it.mode}:${it.durationS / 60}m/${it.distanceM / 1000}km" + if (it.isVehicle) "/gap${it.gapS}/${it.stopsNear}of${it.stopsKnown}" else ""
    } + (run?.let { " run=${it.distanceM}m/${it.durationS}s/paused${it.pausedS}s" } ?: "")
}

@Serializable
enum class PlaceKind {
    @SerialName("home") HOME,
    @SerialName("work") WORK,
    @SerialName("other") OTHER,
}

/**
 * A place: set by the user (an anchor) or learnt from stays. Stays are summarised, never kept
 * one by one: visit count, time spent and when (hour-of-week histogram, 168 buckets, minutes).
 */
@Serializable
data class Place(
    val id: String,
    @Serializable(with = DegreesSerializer::class) val lat: Double,
    @Serializable(with = DegreesSerializer::class) val lon: Double,
    val radiusM: Int = 120,
    val name: String? = null,
    val kind: PlaceKind = PlaceKind.OTHER,
    /** Set (or confirmed) by the user: never moved by learning, and what is joined to it takes its name ([es.makensi.hdyn.core.places.PlaceMerge]). */
    val anchor: Boolean = false,
    val visits: Int = 0,
    val stayMinutes: Long = 0,
    val firstSeen: Long = 0,
    val lastSeen: Long = 0,
    /** Minutes present per hour of week (Monday 00h = 0), capped; empty until learnt. */
    val hourOfWeek: List<Int> = emptyList(),
    /** The user said this is not a place (a traffic jam, a friend's sofa once). */
    val ignored: Boolean = false,
)

@Serializable
enum class TrialOutcome {
    @SerialName("faster") FASTER,
    @SerialName("slower") SLOWER,
    @SerialName("same") SAME,
    /** Stopped by the user, or not travelled enough in time. */
    @SerialName("dropped") DROPPED,
}

/** "Let me try it a few times": another way of doing a route, measured against the usual one. */
@Serializable
data class Trial(
    val id: String,
    val from: String,
    val to: String,
    val mode: Mode,
    val startedAt: Long,
    /** A way already travelled, or else [track]: the line proposed by the map or the timetable. */
    val variantKey: String? = null,
    val track: String = "",
    /** What the user reads for a proposal: the lines to take. Empty = another way by the same mode. */
    val label: String = "",
    val endedAt: Long? = null,
    val outcome: TrialOutcome? = null,
    /** Seconds a trip, positive = quicker than the usual way. */
    val deltaS: Int = 0,
)

/**
 * Everything HDYN has learnt, in one compact file: the thing that is backed up.
 * Raw positions are never kept beyond the trip in progress.
 */
@Serializable
data class Knowledge(
    val version: Int = VERSION,
    val places: List<Place> = emptyList(),
    val trips: List<Trip> = emptyList(),
    /** User's names for route variants, keyed by [es.makensi.hdyn.core.analysis.Variant.key]. */
    val variantNames: Map<String, String> = emptyMap(),
    val nextPlaceNumber: Int = 1,
    /** Ways the user is trying, or tried, on a route ([es.makensi.hdyn.core.analysis.Trials]); newest last, capped. */
    val trials: List<Trial> = emptyList(),
) {
    companion object { const val VERSION = 1 }
}
