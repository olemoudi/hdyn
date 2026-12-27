package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Trips that leave from the chosen place, arrive at it, or both. */
@Serializable
enum class Direction { @SerialName("both") BOTH, @SerialName("arriving") ARRIVING, @SerialName("leaving") LEAVING }

/** Three whole months each; in the southern hemisphere the other way round. */
@Serializable
enum class Season { @SerialName("winter") WINTER, @SerialName("spring") SPRING, @SerialName("summer") SUMMER, @SerialName("autumn") AUTUMN }

@Serializable
enum class GroupBy {
    @SerialName("route") ROUTE,
    @SerialName("mode") MODE,
    @SerialName("weekday") WEEKDAY,
    @SerialName("daytype") DAY_TYPE,
    @SerialName("hour") HOUR,
    @SerialName("season") SEASON,
    @SerialName("month") MONTH,
}

@Serializable
enum class Measure {
    /** Median of the timed trips. */
    @SerialName("typical") TYPICAL,
    /** What 9 trips out of 10 do not exceed. */
    @SerialName("margin") MARGIN,
    @SerialName("count") COUNT,
    @SerialName("total") TOTAL,
    @SerialName("distance") DISTANCE,
    ;
    /** A time of one trip: only comparable between trips of the same route. */
    val perTrip: Boolean get() = this == TYPICAL || this == MARGIN
}

/**
 * What the user is looking at: which trips, how they are grouped and what is measured. Saved with a name and in
 * backups, so serial names are frozen and new fields are additive. Empty sets mean "all".
 */
@Serializable
data class TripView(
    val place: String? = null,
    /** With [place]: the other end. LEAVING + other = the route place → other. */
    val other: String? = null,
    val direction: Direction = Direction.BOTH,
    /** Families ([Paths.family]). */
    val modes: Set<Mode> = emptySet(),
    /** 1 = Monday … 7 = Sunday. */
    val days: Set<Int> = emptySet(),
    val seasons: Set<Season> = emptySet(),
    /** Departure, minutes of the day; from > to crosses midnight. */
    val fromMinute: Int = 0,
    val toMinute: Int = DAY_MINUTES,
    /** The last days up to today; null = no such limit. */
    val lastDays: Int? = null,
    /** Epoch days, both included. */
    val fromDay: Long? = null,
    val toDay: Long? = null,
    val groupBy: GroupBy = GroupBy.ROUTE,
    val measure: Measure = Measure.TYPICAL,
    /** Each group split by way of travelling. */
    val splitByMode: Boolean = false,
    /** The map draws every trip, not one line per way. */
    val everyTrip: Boolean = false,
) {
    val anyTime: Boolean get() = fromMinute == 0 && toMinute == DAY_MINUTES

    /** The same screen without what narrows it down. */
    fun cleared(): TripView = TripView(place, other, direction, groupBy = groupBy, measure = measure, splitByMode = splitByMode, everyTrip = everyTrip)

    companion object { const val DAY_MINUTES = 24 * 60 }
}

@Serializable
data class SavedView(val name: String, val view: TripView)

/** One bar: [key] says which, in the terms of its [GroupBy] (see [Explore.key]). */
data class TripGroup(
    val key: String,
    /** Newest first; without the ones left out of the statistics. */
    val trips: List<Trip>,
    /** Of the timed ones; null when there are none. */
    val stats: Stats?,
    val value: Int?,
    val parts: List<TripGroup> = emptyList(),
) {
    /** How many trips the value stands on. */
    fun basis(m: Measure): Int = if (m.perTrip) stats?.n ?: 0 else trips.size
}

data class Explored(
    /** Everything that matches, newest first, also what is left out of the statistics. */
    val trips: List<Trip>,
    val all: TripGroup,
    val groups: List<TripGroup>,
    /** Routes among the trips; with several, times per trip mix short and long ones. */
    val routes: Int,
)

object Explore {
    const val WEEKDAY = "weekday"
    const val WEEKEND = "weekend"

    fun season(date: LocalDate, south: Boolean): Season = Season.entries[(date.monthValue % 12 / 3 + if (south) 2 else 0) % 4]

    /** From and to, "?" for an end without a place. */
    fun routeKey(t: Trip): String = "${t.fromPlace ?: "?"}>${t.toPlace ?: "?"}"

    private fun local(t: Trip, zone: ZoneId): ZonedDateTime = Instant.ofEpochMilli(t.start).atZone(zone)

    fun accepts(v: TripView, t: Trip, zone: ZoneId, today: LocalDate): Boolean {
        if (v.place != null) {
            val leaves = t.fromPlace == v.place && (v.other == null || t.toPlace == v.other)
            val arrives = t.toPlace == v.place && (v.other == null || t.fromPlace == v.other)
            if (!(when (v.direction) { Direction.BOTH -> leaves || arrives; Direction.LEAVING -> leaves; Direction.ARRIVING -> arrives })) return false
        }
        if (v.modes.isNotEmpty() && Paths.family(t.effectiveMode) !in v.modes) return false
        val at = local(t, zone)
        val date = at.toLocalDate()
        if (v.days.isNotEmpty() && at.dayOfWeek.value !in v.days) return false
        if (v.seasons.isNotEmpty() && season(date, t.fromLat < 0) !in v.seasons) return false
        if (v.lastDays != null && date <= today.minusDays(v.lastDays.toLong())) return false
        if (v.fromDay != null && date.toEpochDay() < v.fromDay) return false
        if (v.toDay != null && date.toEpochDay() > v.toDay) return false
        val m = at.hour * 60 + at.minute
        return if (v.fromMinute <= v.toMinute) m in v.fromMinute until v.toMinute else m >= v.fromMinute || m < v.toMinute
    }

    /** ROUTE "p1>p2", MODE its name, WEEKDAY 1–7, DAY_TYPE weekday/weekend, HOUR 0–23, SEASON its name, MONTH "2026-12". */
    fun key(by: GroupBy, t: Trip, zone: ZoneId): String {
        val at = local(t, zone)
        return when (by) {
            GroupBy.ROUTE -> routeKey(t)
            GroupBy.MODE -> Paths.family(t.effectiveMode).name
            GroupBy.WEEKDAY -> at.dayOfWeek.value.toString()
            GroupBy.DAY_TYPE -> if (at.dayOfWeek.value <= 5) WEEKDAY else WEEKEND
            GroupBy.HOUR -> at.hour.toString()
            GroupBy.SEASON -> season(at.toLocalDate(), t.fromLat < 0).name
            GroupBy.MONTH -> "%04d-%02d".format(java.util.Locale.ROOT, at.year, at.monthValue)
        }
    }

    /** [v] with only the trips of group [key]; null for a route, which has its own screen. */
    fun narrow(v: TripView, key: String): TripView? = when (v.groupBy) {
        GroupBy.ROUTE -> null
        GroupBy.MODE -> v.copy(modes = setOf(Mode.valueOf(key)))
        GroupBy.WEEKDAY -> v.copy(days = setOf(key.toInt()))
        GroupBy.DAY_TYPE -> (if (key == WEEKDAY) (1..5).toSet() else setOf(6, 7)).let { d -> v.copy(days = if (v.days.isEmpty()) d else v.days intersect d) }
        // The hour, cut by the edge of the window already set when it falls inside.
        GroupBy.HOUR -> (key.toInt() * 60).let { h ->
            v.copy(fromMinute = if (v.fromMinute in h until h + 60) v.fromMinute else h, toMinute = if (v.toMinute in h + 1..h + 60) v.toMinute else h + 60)
        }
        GroupBy.SEASON -> v.copy(seasons = setOf(Season.valueOf(key)))
        // "The last 90 days" stays: it may cut the month short.
        GroupBy.MONTH -> LocalDate.parse("$key-01").let { d ->
            v.copy(
                fromDay = maxOf(d.toEpochDay(), v.fromDay ?: Long.MIN_VALUE),
                toDay = minOf(d.plusMonths(1).toEpochDay() - 1, v.toDay ?: Long.MAX_VALUE),
            )
        }
    }

    fun run(trips: List<Trip>, v: TripView, zone: ZoneId, today: LocalDate): Explored {
        val matching = trips.filter { accepts(v, it, zone, today) }.sortedByDescending { it.start }
        val counted = matching.filter { !it.excluded }
        val groups = counted.groupBy { key(v.groupBy, it, zone) }.map { (k, l) ->
            val parts = if (!v.splitByMode || v.groupBy == GroupBy.MODE) emptyList()
            else l.groupBy { Paths.family(it.effectiveMode) }.toSortedMap().map { (m, p) -> group(m.name, p, v.measure) }
            group(k, l, v.measure).copy(parts = parts)
        }
        val ordered = when (v.groupBy) {
            // What is done most first: that is what the user means by "my usual trips".
            GroupBy.ROUTE -> groups.sortedWith(compareByDescending<TripGroup> { if (v.measure.perTrip) it.trips.size else it.value ?: 0 }.thenBy { it.key })
            GroupBy.MODE -> groups.sortedBy { Mode.valueOf(it.key).ordinal }
            GroupBy.WEEKDAY, GroupBy.HOUR -> groups.sortedBy { it.key.toInt() }
            GroupBy.DAY_TYPE -> groups.sortedBy { it.key }
            GroupBy.SEASON -> groups.sortedBy { Season.valueOf(it.key).ordinal }
            GroupBy.MONTH -> groups.sortedByDescending { it.key }
        }
        return Explored(matching, group("", counted, v.measure), ordered, counted.map(::routeKey).distinct().size)
    }

    private fun group(key: String, trips: List<Trip>, m: Measure): TripGroup {
        val timed = trips.filter(Routes::timed).map { it.durationS }.sorted()
        val stats = Stats.of(timed)
        val value = when (m) {
            Measure.TYPICAL -> stats?.medianS
            Measure.MARGIN -> if (timed.isEmpty()) null else Stats.quantile(timed, 0.9)
            Measure.COUNT -> trips.size
            Measure.TOTAL -> trips.sumOf { it.durationS.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            Measure.DISTANCE -> trips.sumOf { it.distanceM.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        return TripGroup(key, trips, stats, value)
    }

    /** A line for the map: one way of doing a route (its latest track stands for all), or one trip. */
    data class Line(val trip: Trip, val count: Int, val routeKey: String?)

    const val MAX_LINES = 150

    /**
     * What to draw for [trips]. Ways come from [routes], worked out already; a trip of no route is its own line.
     * The most travelled first, and no more than [MAX_LINES]: beyond that a map says nothing.
     */
    fun lines(trips: List<Trip>, routes: List<Route>, everyTrip: Boolean): List<Line> {
        val drawable = trips.filter { it.track.isNotEmpty() && !it.excluded }.sortedByDescending { it.start }
        if (everyTrip) return drawable.take(MAX_LINES).map { Line(it, 1, null) }
        val way = HashMap<String, Pair<String, String>>()
        for (r in routes) for (v in r.variants) for (t in v.trips) way[t.id] = v.key to r.key
        return drawable.groupBy { way[it.id]?.first ?: it.id }.values
            .map { l -> Line(l.first(), l.size, way[l.first().id]?.second) }
            .sortedByDescending { it.count }.take(MAX_LINES)
    }

    /** The lines that hold 9 of every 10 trips: what the map frames, so one far journey does not shrink the rest. */
    fun framed(lines: List<Line>): List<Line> {
        val enough = lines.sumOf { it.count } * 0.9
        var sum = 0
        return lines.sortedByDescending { it.count }.takeWhile { (sum < enough).also { _ -> sum += it.count } }
    }
}
