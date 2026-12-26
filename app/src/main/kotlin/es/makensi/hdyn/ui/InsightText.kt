package es.makensi.hdyn.ui

import android.content.Context
import es.makensi.hdyn.R
import es.makensi.hdyn.core.analysis.Insight
import es.makensi.hdyn.core.analysis.Route
import es.makensi.hdyn.core.analysis.Trials
import es.makensi.hdyn.core.analysis.Variant
import es.makensi.hdyn.core.model.Place
import es.makensi.hdyn.core.model.PlaceKind
import es.makensi.hdyn.core.model.Trial
import es.makensi.hdyn.core.model.TrialOutcome
import es.makensi.hdyn.tracking.TripNotifications
import es.makensi.hdyn.ui.components.clockOfMinute
import java.time.format.TextStyle
import java.util.Locale

/** An insight's title and body, outside Compose too: the Home cards and the "did you notice?" notification share it. */
object InsightText {
    fun of(ctx: Context, i: Insight): Pair<String, String> {
        val (title, body) = parts(ctx, i)
        return title to if (i.yearS > 0) body + " " + ctx.getString(R.string.ins_year, hours(ctx, i.yearS)) else body
    }

    /** What is being tried, as the user knows it. */
    fun trialName(ctx: Context, t: Trial, r: Route): String =
        t.variantKey?.let { key -> r.variants.firstOrNull { it.key == key } }?.let { variantName(ctx, it) }
            ?: t.label.ifEmpty { ctx.getString(R.string.trial_other_way) }

    private fun hours(ctx: Context, s: Int) = ctx.getString(R.string.fmt_h, (s + 1800) / 3600)

    private fun parts(ctx: Context, i: Insight): Pair<String, String> {
        val is24 = android.text.format.DateFormat.is24HourFormat(ctx)
        return when (i) {
            is Insight.FasterVariant -> {
                val route = ctx.getString(R.string.route_from_to, placeName(ctx, i.route.from), placeName(ctx, i.route.to))
                ctx.getString(R.string.ins_faster_title, variantName(ctx, i.c.faster)) to
                    ctx.getString(
                        R.string.ins_faster_body, route, variantName(ctx, i.c.faster), delta(ctx, i.c.medianDeltaS),
                        variantName(ctx, i.c.slower), (i.c.probability * 10).toInt().coerceIn(1, 10),
                    )
            }
            is Insight.DepartureTime -> {
                val route = ctx.getString(R.string.route_from_to, placeName(ctx, i.route.from), placeName(ctx, i.route.to))
                val time = clockOfMinute(i.splitMinute, is24)
                if (i.earlierIsFaster) {
                    ctx.getString(R.string.ins_depart_early_title, time) to
                        ctx.getString(R.string.ins_depart_early_body, route, variantName(ctx, i.variant), time, delta(ctx, i.deltaS), i.nEarly, i.nLate)
                } else {
                    ctx.getString(R.string.ins_depart_late_title, time) to
                        ctx.getString(R.string.ins_depart_late_body, route, variantName(ctx, i.variant), time, delta(ctx, i.deltaS), i.nLate, i.nEarly)
                }
            }
            is Insight.SlowDay -> {
                val route = ctx.getString(R.string.route_from_to, placeName(ctx, i.route.from), placeName(ctx, i.route.to))
                val day = i.day.getDisplayName(TextStyle.FULL, Locale.getDefault())
                ctx.getString(R.string.ins_slowday_title, day) to
                    ctx.getString(R.string.ins_slowday_body, route, variantName(ctx, i.variant), day, delta(ctx, i.deltaS), i.n)
            }
            is Insight.Trend -> {
                val route = ctx.getString(R.string.route_from_to, placeName(ctx, i.route.from), placeName(ctx, i.route.to))
                if (i.deltaS > 0) {
                    ctx.getString(R.string.ins_trend_up_title, route) to
                        ctx.getString(R.string.ins_trend_up_body, variantName(ctx, i.variant), delta(ctx, i.deltaS), i.recentN, i.beforeN)
                } else {
                    ctx.getString(R.string.ins_trend_down_title, route) to
                        ctx.getString(R.string.ins_trend_down_body, variantName(ctx, i.variant), delta(ctx, i.deltaS), i.recentN, i.beforeN)
                }
            }
            is Insight.MapRoute -> {
                val r = i.advice.route
                val route = ctx.getString(R.string.route_from_to, placeName(ctx, r.from), placeName(ctx, r.to))
                ctx.getString(R.string.ins_map_fast_title) to
                    ctx.getString(R.string.ins_map_fast_body, route, delta(ctx, i.p.savedS), variantName(ctx, i.advice.own))
            }
            is Insight.TransitRoute -> {
                val r = i.advice.route
                val route = ctx.getString(R.string.route_from_to, placeName(ctx, r.from), placeName(ctx, r.to))
                ctx.getString(R.string.ins_transit_title) to ctx.getString(
                    R.string.ins_transit_body, route, i.advice.check.legs.joinToString(" + ") { it.line }, delta(ctx, i.savedS), variantName(ctx, i.advice.own),
                )
            }
            is Insight.TrialResult -> {
                val name = trialName(ctx, i.trial, i.route)
                val title = when (i.trial.outcome) {
                    TrialOutcome.FASTER -> ctx.getString(R.string.trial_faster, name, delta(ctx, i.trial.deltaS))
                    TrialOutcome.SLOWER -> ctx.getString(R.string.trial_slower, name, delta(ctx, i.trial.deltaS))
                    else -> ctx.getString(R.string.trial_same, name)
                }
                title to ctx.getString(R.string.trial_body, ctx.getString(R.string.route_from_to, placeName(ctx, i.route.from), placeName(ctx, i.route.to)), Trials.TARGET)
            }
            is Insight.SuggestPlace -> {
                val name = placeName(ctx, i.place)
                val near = near(ctx, i.near)
                val arrive = i.stats.arriveMinute?.let { ctx.getString(R.string.ins_usually_arrive, clockOfMinute(it, is24)) } ?: ""
                if (i.byTime) {
                    ctx.getString(R.string.ins_suggest_time_title, name) to
                        ctx.getString(R.string.ins_suggest_time_body, duration(ctx, i.stats.last4WeeksS), i.stats.visitsLast4Weeks, near, arrive)
                } else {
                    ctx.getString(R.string.ins_suggest_visits_title, name) to
                        ctx.getString(R.string.ins_suggest_visits_body, i.stats.visitsLast4Weeks, near, arrive)
                }
            }
            is Insight.SuggestSpot -> {
                val where = i.near?.let { ctx.getString(R.string.near_place, distance(ctx, it.distanceM), placeName(ctx, it.place)) }
                    ?: ctx.getString(R.string.near_nothing)
                ctx.getString(R.string.ins_suggest_spot_title) to
                    ctx.getString(R.string.ins_suggest_spot_body, i.spot.days, where, delta(ctx, i.spot.medianStayS))
            }
            is Insight.PlaceGuess -> {
                val kind = ctx.getString(if (i.kind == PlaceKind.HOME) R.string.kind_home_lower else R.string.kind_work_lower)
                ctx.getString(R.string.ins_guess_title, placeName(ctx, i.place), kind) to
                    ctx.getString(if (i.kind == PlaceKind.HOME) R.string.ins_guess_home_body else R.string.ins_guess_work_body, i.place.visits)
            }
        }
    }

    private fun placeName(ctx: Context, p: Place?): String {
        if (p == null) return ctx.getString(R.string.place_unknown)
        p.name?.takeIf { it.isNotBlank() }?.let { return it }
        if (p.anchor) when (p.kind) {
            PlaceKind.HOME -> return ctx.getString(R.string.kind_home)
            PlaceKind.WORK -> return ctx.getString(R.string.kind_work)
            PlaceKind.OTHER -> Unit
        }
        return ctx.getString(R.string.place_n, p.id.removePrefix("p").toIntOrNull() ?: 0)
    }

    private fun near(ctx: Context, n: es.makensi.hdyn.core.analysis.Near?): String =
        n?.let { " " + ctx.getString(R.string.near_place_paren, distance(ctx, it.distanceM), placeName(ctx, it.place)) } ?: ""

    private fun distance(ctx: Context, m: Int): String =
        if (m < 1000) ctx.getString(R.string.fmt_m, (m + 50) / 100 * 100) else ctx.getString(R.string.fmt_km, m / 1000.0)

    private fun duration(ctx: Context, seconds: Long): String = delta(ctx, seconds.toInt())

    private fun variantName(ctx: Context, v: Variant): String =
        v.name ?: ctx.getString(R.string.variant_letter, v.letter.toString(), ctx.getString(TripNotifications.modeLabel(v.mode)))

    private fun delta(ctx: Context, seconds: Int): String {
        val min = ((kotlin.math.abs(seconds) + 30) / 60)
        return if (min < 60) ctx.getString(R.string.fmt_min, min) else ctx.getString(R.string.fmt_h_min, min / 60, min % 60)
    }
}
