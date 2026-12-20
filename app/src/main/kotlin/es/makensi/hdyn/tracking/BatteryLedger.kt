package es.makensi.hdyn.tracking

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import es.makensi.hdyn.core.battery.BatteryCost
import es.makensi.hdyn.core.battery.DrainSampler
import es.makensi.hdyn.diag.DiagLog
import java.time.LocalDate

/**
 * What tracking cost, per day, kept 14 days: seconds of GPS and of Wi-Fi/cell positions and probes —
 * **only off the charger** (on it they cost no battery; they are kept apart for the diagnostics) — and
 * the whole phone's measured drain from level samples taken at moments HDYN is awake anyway (watchdog,
 * service changes, app shown): no extra wake-ups. [summary] turns it into % of battery (see [BatteryCost]).
 * The daily GPS budget counts unplugged minutes too.
 */
class BatteryLedger(private val ctx: Context) {
    private val p = ctx.getSharedPreferences("battery_ledger", Context.MODE_PRIVATE)

    private fun key(d: LocalDate, what: String) = "$d.$what"

    data class Now(val levelTenths: Int, val plugged: Boolean, val capacityMah: Double?)

    /** Battery level, charger and capacity from the sticky broadcast and BatteryManager; null when unreadable. */
    fun now(): Now? = runCatching {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val counterUah = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: Int.MIN_VALUE
        val pct = level * 100.0 / scale
        // Full capacity = charge left / fraction left; only trusted at a level where the ratio is stable.
        val capacity = if (counterUah > 0 && pct >= 20) counterUah / 1000.0 / (pct / 100.0) else null
        Now(level * 1000 / scale, plugged, capacity?.takeIf { it in 1500.0..12000.0 })
    }.getOrNull()

    @Synchronized fun add(gpsS: Long = 0, netS: Long = 0, probes: Int = 0) {
        val d = LocalDate.now()
        val plugged = now()?.plugged == true
        val e = p.edit().putBoolean(key(d, "active"), true)
        if (plugged) {
            e.putLong(key(d, "gpsPlugged"), p.getLong(key(d, "gpsPlugged"), 0) + gpsS)
        } else {
            e.putLong(key(d, "gps"), p.getLong(key(d, "gps"), 0) + gpsS)
                .putLong(key(d, "net"), p.getLong(key(d, "net"), 0) + netS)
                .putInt(key(d, "probes"), p.getInt(key(d, "probes"), 0) + probes)
        }
        e.apply()
        prune(d)
    }

    /** One level sample; the drop since the previous one counts only if both were off the charger. */
    @Synchronized fun sample(why: String) {
        val n = now() ?: return
        val at = System.currentTimeMillis()
        val prev = if (p.contains("last.at")) DrainSampler.Sample(p.getLong("last.at", 0), p.getInt("last.level", 0), p.getBoolean("last.plugged", true)) else null
        val next = DrainSampler.Sample(at, n.levelTenths, n.plugged)
        val d = LocalDate.now()
        val e = p.edit().putLong("last.at", at).putInt("last.level", n.levelTenths).putBoolean("last.plugged", n.plugged).putBoolean(key(d, "active"), true)
        DrainSampler.between(prev, next)?.let {
            e.putInt(key(d, "drain"), p.getInt(key(d, "drain"), 0) + it.drainTenths)
                .putLong(key(d, "observed"), p.getLong(key(d, "observed"), 0) + it.seconds)
        }
        n.capacityMah?.let { e.putFloat("capacity", it.toFloat()) }
        e.apply()
        if (prev?.plugged != n.plugged) DiagLog.i("Battery", "charger ${if (n.plugged) "on" else "off"} at ${n.levelTenths / 10}% ($why)")
    }

    fun day(d: LocalDate = LocalDate.now()) = BatteryCost.Day(
        d, p.getLong(key(d, "gps"), 0), p.getLong(key(d, "net"), 0), p.getInt(key(d, "probes"), 0),
        p.getInt(key(d, "drain"), 0), p.getLong(key(d, "observed"), 0), p.getBoolean(key(d, "active"), false),
    )

    fun gpsPluggedS(d: LocalDate = LocalDate.now()) = p.getLong(key(d, "gpsPlugged"), 0)

    fun lastDays(n: Int = DAYS): List<BatteryCost.Day> = (0 until n).map { day(LocalDate.now().minusDays(it.toLong())) }

    fun capacityMah(): Double = p.getFloat("capacity", 0f).toDouble().takeIf { it > 0 } ?: BatteryCost.DEFAULT_CAPACITY_MAH
    fun capacityMeasured(): Boolean = p.getFloat("capacity", 0f) > 0

    fun summary(): BatteryCost.Summary = BatteryCost.summarize(lastDays(), LocalDate.now(), capacityMah())

    fun gpsMinutesToday(): Long = day().gpsS / 60

    private fun prune(today: LocalDate) {
        val cutoff = today.minusDays(DAYS.toLong()).toString()
        val old = p.all.keys.filter { !it.startsWith("last.") && it != "capacity" && it.substringBefore('.') < cutoff }
        if (old.isNotEmpty()) p.edit().apply { old.forEach(::remove) }.apply()
    }

    companion object { const val DAYS = 14 }
}
