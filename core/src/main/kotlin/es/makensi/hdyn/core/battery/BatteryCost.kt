package es.makensi.hdyn.core.battery

import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * The user's battery choice. Its only lever is the daily GPS budget: at rest HDYN never uses GPS, and
 * past the budget trips are measured with Wi-Fi/cell positions (still timed, rougher tracks).
 * Serial names are frozen (settings and backups).
 */
@Serializable
enum class PowerLevel(val gpsBudgetMin: Int) {
    @SerialName("low") LOW(20),
    @SerialName("medium") MEDIUM(45),
    @SerialName("high") HIGH(90),
}

/**
 * What tracking costs, in % of the battery. Android gives an app no way to measure its own drain, so
 * HDYN's share is **estimated** from what it switched on (minutes of GPS, minutes of Wi-Fi/cell
 * positions, probes) and the battery's capacity. Only time off the charger counts: GPS on the charger
 * costs no battery. Next to it, what *can* be measured: how fast the whole phone drains while unplugged.
 */
object BatteryCost {
    /**
     * Extra current while HDYN holds GPS at a 10 s interval (receiver + wake-ups), mA. On the high side
     * on purpose: an estimate the user reads as "what it costs" must not flatter.
     */
    const val GPS_MA = 60.0
    /** Extra current while positions come from Wi-Fi/cell at 15–60 s, mA. */
    const val NET_MA = 8.0
    /** Each probe: a wake-up, a balanced request, a foreground service start, mAh. */
    const val PROBE_MAH = 0.15
    /** At rest: geofence, activity transitions, the 30-min watchdog, mAh a day. */
    const val REST_MAH_PER_DAY = 1.0
    const val DEFAULT_CAPACITY_MAH = 4500.0

    /** One day as recorded (seconds off the charger only). [observedS]: unplugged time covered by drain samples. */
    data class Day(
        val date: LocalDate,
        val gpsS: Long = 0,
        val netS: Long = 0,
        val probes: Int = 0,
        /** Whole-phone battery drop while unplugged, in tenths of a percent. */
        val drainTenths: Int = 0,
        val observedS: Long = 0,
        /** HDYN was running that day (any record at all). */
        val active: Boolean = false,
    )

    /**
     * The most a day can cost at [level]: its whole GPS budget, an hour of Wi-Fi/cell positions and a
     * dozen probes (a busy day; most cost less).
     */
    fun worstDayPct(level: PowerLevel, capacityMah: Double): Double =
        estimatePct(Day(LocalDate.MIN, gpsS = level.gpsBudgetMin * 60L, netS = 3600, probes = 12, active = true), capacityMah)

    fun estimatePct(d: Day, capacityMah: Double): Double {
        if (!d.active) return 0.0
        val mah = d.gpsS / 3600.0 * GPS_MA + d.netS / 3600.0 * NET_MA + d.probes * PROBE_MAH + REST_MAH_PER_DAY
        return mah / capacityMah.coerceAtLeast(1000.0) * 100.0
    }

    data class Summary(
        /** Mean over complete days HDYN ran (today alone when there is no complete day yet). */
        val avgPct: Double,
        val maxPct: Double,
        val maxDay: LocalDate?,
        val todayPct: Double,
        val days: Int,
        /** Whole phone, % per 24 h unplugged; null with less than 6 h observed. */
        val phonePctPerDay: Double?,
        val observedH: Double,
    )

    fun summarize(days: List<Day>, today: LocalDate, capacityMah: Double): Summary {
        val active = days.filter { it.active }
        val pct = active.associate { it.date to estimatePct(it, capacityMah) }
        val complete = active.filter { it.date < today }
        val avgBase = complete.ifEmpty { active }
        val avg = if (avgBase.isEmpty()) 0.0 else avgBase.sumOf { pct.getValue(it.date) } / avgBase.size
        val max = active.maxByOrNull { pct.getValue(it.date) }
        val observedS = days.sumOf { it.observedS }
        val phone = if (observedS >= 6 * 3600) days.sumOf { it.drainTenths } / 10.0 / (observedS / 86_400.0) else null
        return Summary(
            avgPct = avg,
            maxPct = max?.let { pct.getValue(it.date) } ?: 0.0,
            maxDay = max?.date,
            todayPct = pct[today] ?: 0.0,
            days = avgBase.size,
            phonePctPerDay = phone,
            observedH = observedS / 3600.0,
        )
    }

    /** "0.8" / "12": one decimal below 10 %, none above. Screens pass the user's [locale]; logs keep the point. */
    fun fmt(pct: Double, locale: java.util.Locale = java.util.Locale.ROOT): String = if (pct < 10) "%.1f".format(locale, pct) else pct.roundToInt().toString()
}

/**
 * Whole-phone drain from battery level samples. A drop counts only between two consecutive samples that
 * were both off the charger, close enough in time (a gap may hide a charge), and with the level not
 * rising (a rise means it was charged in between).
 */
object DrainSampler {
    data class Sample(val atMs: Long, val levelTenths: Int, val plugged: Boolean)
    data class Interval(val endMs: Long, val drainTenths: Int, val seconds: Long)

    const val MAX_GAP_MS = 3 * 3600_000L

    fun between(prev: Sample?, next: Sample): Interval? {
        if (prev == null || prev.plugged || next.plugged) return null
        val gap = next.atMs - prev.atMs
        if (gap <= 0 || gap > MAX_GAP_MS) return null
        if (next.levelTenths > prev.levelTenths) return null
        return Interval(next.atMs, prev.levelTenths - next.levelTenths, gap / 1000)
    }
}
