package es.makensi.hdyn.ui.explore

import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import es.makensi.hdyn.R
import es.makensi.hdyn.core.analysis.Direction
import es.makensi.hdyn.core.analysis.Season
import es.makensi.hdyn.core.analysis.TripView
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.places.Places
import es.makensi.hdyn.ui.components.SectionTitle
import es.makensi.hdyn.ui.components.SwitchRow
import es.makensi.hdyn.ui.components.clockOfMinute
import es.makensi.hdyn.ui.components.modeLabel
import es.makensi.hdyn.ui.components.placeName
import es.makensi.hdyn.ui.theme.Spacing
import java.time.format.TextStyle

private const val DAY_MS = 86_400_000L
private const val STEP_MIN = 30

/** The filters take the place of [page], which is as it was when they close. */
@Composable
fun WithFilters(state: ExploreState, matching: Int?, places: List<Place>, page: @Composable () -> Unit) {
    val holder = rememberSaveableStateHolder()
    // A tab is already under the status bar; a detail screen is not.
    if (state.filtering) Box(if (state.scope == Scope.ALL) Modifier else Modifier.statusBarsPadding()) { FilterPane(state, matching, places) }
    else holder.SaveableStateProvider("page") { page() }
}

/** Every way to choose trips, on its own page over the analysis; each touch counts at once. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun FilterPane(state: ExploreState, matching: Int?, places: List<Place>) {
    val v = state.view
    fun set(n: TripView) = state.set(n)
    val close = { state.filtering = false }
    var dates by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = Spacing.l, top = Spacing.l, end = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.filters), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = close) { Icon(Icons.Outlined.Close, stringResource(R.string.close)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l)) {
            if (state.scope != Scope.ROUTE) {
                val options = remember(places) { places.filter { !it.ignored && Places.isKnown(it) }.sortedWith(compareByDescending<Place> { it.anchor }.thenByDescending { it.visits }) }
                val byId = places.associateBy { it.id }
                if (state.scope == Scope.PLACE) SectionTitle(stringResource(R.string.filter_direction))
                if (state.scope == Scope.ALL) Picker(stringResource(R.string.filter_place), listOf(null) + options.map { it.id }, v.place, { if (it == null) stringResource(R.string.filter_any_place) else placeName(byId[it]) }) {
                    set(if (it == null) v.copy(place = null, other = null, direction = Direction.BOTH) else v.copy(place = it, other = v.other.takeIf { o -> o != it }))
                }
                if (v.place != null) {
                    Chips(Direction.entries, { it == v.direction }, { stringResource(directionLabel(it)) }) { set(v.copy(direction = it)) }
                    Picker(stringResource(R.string.filter_other), listOf(null) + options.map { it.id }.filter { it != v.place }, v.other, { if (it == null) stringResource(R.string.filter_any_place) else placeName(byId[it]) }) { set(v.copy(other = it)) }
                }
            }
            SectionTitle(stringResource(R.string.by_mode))
            Chips(listOf(Mode.WALK, Mode.RUN, Mode.BIKE, Mode.CAR, Mode.TRANSIT), { it in v.modes }, { modeLabel(it) }) { set(v.copy(modes = v.modes.toggle(it))) }
            SectionTitle(stringResource(R.string.by_weekday))
            Chips(listOf((1..5).toSet(), setOf(6, 7)), { it == v.days }, { daysText(it) }) { set(v.copy(days = if (v.days == it) emptySet() else it)) }
            Chips((1..7).toList(), { it in v.days }, { dayName(it, TextStyle.SHORT_STANDALONE) }) { d -> set(v.copy(days = v.days.toggle(d).let { if (it.size == 7) emptySet() else it })) }
            SectionTitle(stringResource(R.string.by_hour))
            Chips(listOf(0 to TripView.DAY_MINUTES, 300 to 720, 720 to 1200, 1200 to 300), { it == v.fromMinute to v.toMinute }, {
                stringResource(when (it.first) { 0 -> R.string.filter_all_day; 300 -> R.string.filter_morning; 720 -> R.string.filter_afternoon; else -> R.string.filter_night })
            }) { set(v.copy(fromMinute = it.first, toMinute = it.second)) }
            // Lists, not a slider: a slider under the thumb changes on the way down the page, and cannot cross midnight.
            val is24 = DateFormat.is24HourFormat(LocalContext.current)
            val times = (0 until TripView.DAY_MINUTES step STEP_MIN).toList()
            Picker(stringResource(R.string.time_from), times, v.fromMinute, { clockOfMinute(it, is24) }) { if (it != v.toMinute) set(v.copy(fromMinute = it)) }
            Picker(stringResource(R.string.time_to), times.drop(1) + TripView.DAY_MINUTES, v.toMinute, { if (it == TripView.DAY_MINUTES && is24) "24:00" else clockOfMinute(it % TripView.DAY_MINUTES, is24) }) {
                if (it != v.fromMinute) set(v.copy(toMinute = it))
            }
            SectionTitle(stringResource(R.string.by_season))
            Chips(listOf(Season.WINTER, Season.SPRING, Season.SUMMER, Season.AUTUMN), { it in v.seasons }, { stringResource(seasonLabel(it)) }) { s -> set(v.copy(seasons = v.seasons.toggle(s).let { if (it.size == 4) emptySet() else it })) }
            SectionTitle(stringResource(R.string.filter_period))
            val custom = v.fromDay != null || v.toDay != null
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                listOf(null, 30, 90, 365).forEach { d ->
                    FilterChip(
                        selected = !custom && v.lastDays == d, onClick = { set(v.copy(lastDays = d, fromDay = null, toDay = null)) },
                        label = { Text(if (d == null) stringResource(R.string.period_all) else stringResource(R.string.period_last_days, d)) },
                    )
                }
                FilterChip(selected = custom, onClick = { dates = true }, label = { Text(if (custom) periodText(v)!! else stringResource(R.string.period_dates)) })
            }
            SectionTitle(stringResource(R.string.filter_drawing))
            SwitchRow(stringResource(R.string.split_mode), null, v.splitByMode) { set(v.copy(splitByMode = it)) }
            SwitchRow(stringResource(R.string.every_trip), null, v.everyTrip) { set(v.copy(everyTrip = it)) }
        }
        Row(Modifier.fillMaxWidth().padding(Spacing.l), horizontalArrangement = Arrangement.spacedBy(Spacing.m, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { set(cleared(state)) }, enabled = v != cleared(state)) { Text(stringResource(R.string.filters_clear)) }
            Button(onClick = close) { Text(if (matching == null) stringResource(R.string.close) else pluralStringResource(R.plurals.filters_show, matching, matching)) }
        }
    }
    if (dates) {
        val picker = rememberDateRangePickerState(v.fromDay?.times(DAY_MS), v.toDay?.times(DAY_MS))
        DatePickerDialog(
            onDismissRequest = { dates = false },
            confirmButton = {
                TextButton(enabled = picker.selectedStartDateMillis != null, onClick = {
                    dates = false
                    val from = picker.selectedStartDateMillis!! / DAY_MS
                    set(v.copy(lastDays = null, fromDay = from, toDay = picker.selectedEndDateMillis?.div(DAY_MS) ?: from))
                }) { Text(stringResource(R.string.period_use)) }
            },
            dismissButton = { TextButton(onClick = { dates = false }) { Text(stringResource(R.string.cancel)) } },
        ) {
            // Its own headline does not fit in a dialog in Spanish; the days chosen are marked on the calendar.
            DateRangePicker(picker, Modifier.weight(1f).padding(top = Spacing.l), title = null, headline = null, showModeToggle = false)
        }
    }
}

/** Without filters; what the screen itself is about stays. */
private fun cleared(s: ExploreState): TripView = s.view.cleared().let {
    when (s.scope) {
        Scope.ALL -> it.copy(place = null, other = null, direction = Direction.BOTH)
        Scope.PLACE -> it.copy(other = null, direction = Direction.BOTH)
        Scope.ROUTE -> it
    }
}

private fun <T> Set<T>.toggle(x: T): Set<T> = if (x in this) this - x else this + x

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<T>, selected: (T) -> Boolean, name: @Composable (T) -> String, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        options.forEach { o -> FilterChip(selected = selected(o), onClick = { onPick(o) }, label = { Text(name(o)) }) }
    }
}
