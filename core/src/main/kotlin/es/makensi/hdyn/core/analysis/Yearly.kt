package es.makensi.hdyn.core.analysis

import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip

/** What a route costs, or a change saves, in a year at the pace of the last three months. */
object Yearly {
    private const val DAY_MS = 86_400_000L
    const val WINDOW_DAYS = 91
    /** With less history than this the pace is taken over it anyway: one busy week is not a year. */
    const val MIN_SPAN_DAYS = 28
    private const val MIN_COST_TRIPS = 4
    private const val MIN_COST_DAYS = 14

    private fun recent(trips: List<Trip>, now: Long) = trips.filter { it.start > now - WINDOW_DAYS * DAY_MS }

    private fun factor(trips: List<Trip>, now: Long): Double {
        val first = trips.minOfOrNull { it.start } ?: return 0.0
        return 365.0 / ((now - first) / DAY_MS).coerceIn(MIN_SPAN_DAYS.toLong(), WINDOW_DAYS.toLong())
    }

    /** How many times a year; 0 when not travelled in the last three months. */
    fun trips(trips: List<Trip>, now: Long): Double = recent(trips, now).size * factor(trips, now)

    data class Cost(val movingS: Long, val waitingS: Long)

    /** Null while there is too little to project. */
    fun cost(r: Route, now: Long): Cost? {
        val all = r.trips
        val last = recent(all, now).filter { !it.excluded }
        val first = all.minOfOrNull { it.start } ?: return null
        if (last.size < MIN_COST_TRIPS || now - first < MIN_COST_DAYS * DAY_MS) return null
        val f = factor(all, now)
        return Cost((last.sumOf { it.durationS.toLong() } * f).toLong(), (last.sumOf { waitS(it).toLong() } * f).toLong())
    }

    /** Waiting for public transport; an errand on the way is not a wait. */
    private fun waitS(t: Trip): Int {
        if (t.effectiveMode != Mode.TRANSIT) return 0
        return (t.legs.filter { it.mode == Mode.WAIT }.sumOf { it.durationS } - t.stops.filter { it.visit }.sumOf { it.durationS }).coerceAtLeast(0)
    }
}
