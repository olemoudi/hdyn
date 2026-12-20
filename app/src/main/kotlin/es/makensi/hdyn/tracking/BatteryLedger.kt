package es.makensi.hdyn.tracking

import android.content.Context
import java.time.LocalDate

/**
 * What tracking cost today, in the only units that matter for the battery: minutes of GPS,
 * minutes of Wi-Fi/cell positions, and probes started. Past [Settings.gpsBudgetMin] the
 * service stops using GPS for the rest of the day (positions get coarser, trips are still
 * timed). Kept for 14 days for the diagnostics and the settings screen.
 */
class BatteryLedger(ctx: Context) {
    private val p = ctx.getSharedPreferences("battery_ledger", Context.MODE_PRIVATE)

    data class Day(val date: LocalDate, val gpsS: Long, val netS: Long, val probes: Int, val trips: Int)

    private fun key(d: LocalDate, what: String) = "$d.$what"

    @Synchronized fun add(gpsS: Long = 0, netS: Long = 0, probes: Int = 0, trips: Int = 0) {
        val d = LocalDate.now()
        p.edit()
            .putLong(key(d, "gps"), p.getLong(key(d, "gps"), 0) + gpsS)
            .putLong(key(d, "net"), p.getLong(key(d, "net"), 0) + netS)
            .putInt(key(d, "probes"), p.getInt(key(d, "probes"), 0) + probes)
            .putInt(key(d, "trips"), p.getInt(key(d, "trips"), 0) + trips)
            .apply()
        prune(d)
    }

    fun day(d: LocalDate = LocalDate.now()) = Day(d, p.getLong(key(d, "gps"), 0), p.getLong(key(d, "net"), 0), p.getInt(key(d, "probes"), 0), p.getInt(key(d, "trips"), 0))

    fun lastDays(n: Int = 7): List<Day> = (0 until n).map { day(LocalDate.now().minusDays(it.toLong())) }

    fun gpsMinutesToday(): Long = day().gpsS / 60

    private fun prune(today: LocalDate) {
        val cutoff = today.minusDays(14).toString()
        val old = p.all.keys.filter { it.substringBefore('.') < cutoff }
        if (old.isNotEmpty()) p.edit().apply { old.forEach(::remove) }.apply()
    }
}
