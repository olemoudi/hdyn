package es.makensi.hdyn.ui.explore

import es.makensi.hdyn.ui.loaded
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.Analysis
import es.makensi.hdyn.R
import es.makensi.hdyn.core.analysis.Direction
import es.makensi.hdyn.core.analysis.Explore
import es.makensi.hdyn.core.analysis.Explored
import es.makensi.hdyn.core.analysis.GroupBy
import es.makensi.hdyn.core.analysis.Measure
import es.makensi.hdyn.core.analysis.Season
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.ui.components.clockOfMinute
import es.makensi.hdyn.ui.components.distance
import es.makensi.hdyn.ui.components.duration
import es.makensi.hdyn.ui.components.modeLabel
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.map.DrawnTrips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** What an analysis is about: its screen fixes these fields of the view, so they are not offered as filters. */
enum class Scope { ALL, PLACE, ROUTE }

/** The view on screen and the ones it was narrowed from, for "back". */
class ExploreState(val scope: Scope, views: List<TripView>, filtering: Boolean = false, allTrips: Boolean = false) {
    var views by mutableStateOf(views)
        private set
    var filtering by mutableStateOf(filtering)
    var allTrips by mutableStateOf(allTrips)
    val view: TripView get() = views.last()

    /** The same question asked otherwise: replaces the view. */
    fun set(v: TripView) { views = views.dropLast(1) + v }
    /** A closer look: back undoes it. */
    fun narrow(v: TripView) { views = (views + v).takeLast(20) }
    fun undo() { if (views.size > 1) views = views.dropLast(1) }
    fun reset(v: TripView) { views = listOf(v) }
}

private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

@Composable
fun rememberExploreState(scope: Scope, initial: TripView): ExploreState = rememberSaveable(
    saver = listSaver(
        save = { s -> listOf(s.filtering.toString(), s.allTrips.toString()) + s.views.map { json.encodeToString(TripView.serializer(), it) } },
        restore = { l -> ExploreState(scope, l.drop(2).map { json.decodeFromString(TripView.serializer(), it) }, l[0].toBoolean(), l[1].toBoolean()) },
    ),
) { ExploreState(scope, listOf(initial)) }

data class ExploreData(val view: TripView, val explored: Explored, val drawn: DrawnTrips)

/** Off the main thread; the last answer stays on screen while the next is worked out. Null only before the first. */
@Composable
fun exploreData(view: TripView, analysis: Analysis): State<ExploreData?> = loaded("explore", view, analysis) {
    if (!analysis.ready) null else withContext(Dispatchers.Default) {
        val e = Explore.run(analysis.knowledge.trips, view, ZoneId.systemDefault(), LocalDate.now())
        ExploreData(view, e, DrawnTrips.of(Explore.lines(e.trips, analysis.routes, view.everyTrip)))
    }
}

// ── Words ────────────────────────────────────────────────────────────────────

@Composable
fun locale(): Locale = LocalConfiguration.current.locales[0]

fun groupByLabel(g: GroupBy): Int = when (g) {
    GroupBy.ROUTE -> R.string.by_route
    GroupBy.MODE -> R.string.by_mode
    GroupBy.WEEKDAY -> R.string.by_weekday
    GroupBy.DAY_TYPE -> R.string.by_daytype
    GroupBy.HOUR -> R.string.by_hour
    GroupBy.SEASON -> R.string.by_season
    GroupBy.MONTH -> R.string.by_month
}

fun measureLabel(m: Measure): Int = when (m) {
    Measure.TYPICAL -> R.string.measure_typical
    Measure.MARGIN -> R.string.measure_margin
    Measure.COUNT -> R.string.measure_count
    Measure.TOTAL -> R.string.measure_total
    Measure.DISTANCE -> R.string.measure_distance
}

fun seasonLabel(s: Season): Int = when (s) {
    Season.WINTER -> R.string.season_winter
    Season.SPRING -> R.string.season_spring
    Season.SUMMER -> R.string.season_summer
    Season.AUTUMN -> R.string.season_autumn
}

fun directionLabel(d: Direction): Int = when (d) {
    Direction.BOTH -> R.string.dir_both
    Direction.ARRIVING -> R.string.dir_arriving
    Direction.LEAVING -> R.string.dir_leaving
}

@Composable
fun dayName(day: Int, style: TextStyle = TextStyle.FULL_STANDALONE): String =
    DayOfWeek.of(day).getDisplayName(style, locale()).replaceFirstChar { it.titlecase(locale()) }

@Composable
fun daysText(days: Set<Int>): String = when (days) {
    (1..5).toSet() -> stringResource(R.string.filter_weekdays)
    setOf(6, 7) -> stringResource(R.string.filter_weekend)
    else -> days.sorted().map { dayName(it, if (days.size == 1) TextStyle.FULL_STANDALONE else TextStyle.SHORT_STANDALONE) }.joinToString(", ")
}

@Composable
fun windowText(from: Int, to: Int): String {
    val is24 = DateFormat.is24HourFormat(LocalContext.current)
    // The end of the day is 24:00, or "all day" would read 00:00–00:00.
    val end = if (to == TripView.DAY_MINUTES && is24) "24:00" else clockOfMinute(to % TripView.DAY_MINUTES, is24)
    return stringResource(R.string.time_range, clockOfMinute(from % TripView.DAY_MINUTES, is24), end)
}

@Composable
fun periodText(v: TripView): String? {
    val f = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale())
    val from = v.fromDay?.let { LocalDate.ofEpochDay(it).format(f) }
    val to = v.toDay?.let { LocalDate.ofEpochDay(it).format(f) }
    return when {
        from != null && from == to -> from
        from != null && to != null -> stringResource(R.string.time_range, from, to)
        from != null -> stringResource(R.string.period_since, from)
        to != null -> stringResource(R.string.period_until, to)
        v.lastDays != null -> stringResource(R.string.period_last_days, v.lastDays!!)
        else -> null
    }
}

@Composable
fun groupLabel(by: GroupBy, key: String, places: Map<String, Place>): String = when (by) {
    GroupBy.ROUTE -> key.split('>').let { (a, b) ->
        if (a == b && a != "?") stringResource(R.string.trip_loop_from, placeName(places[a])) else stringResource(R.string.route_from_to, placeName(places[a]), placeName(places[b]))
    }
    GroupBy.MODE -> modeLabel(Mode.valueOf(key))
    GroupBy.WEEKDAY -> dayName(key.toInt())
    GroupBy.DAY_TYPE -> stringResource(if (key == Explore.WEEKDAY) R.string.filter_weekdays else R.string.filter_weekend)
    GroupBy.HOUR -> windowText(key.toInt() * 60, key.toInt() * 60 + 60)
    GroupBy.SEASON -> stringResource(seasonLabel(Season.valueOf(key)))
    GroupBy.MONTH -> LocalDate.parse("$key-01").format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale(), "LLLLyyyy"), locale())).replaceFirstChar { it.titlecase(locale()) }
}

@Composable
fun measured(m: Measure, value: Int): String = when (m) {
    Measure.TYPICAL, Measure.MARGIN, Measure.TOTAL -> duration(value)
    Measure.COUNT -> "%,d".format(locale(), value)
    Measure.DISTANCE -> distance(value)
}
