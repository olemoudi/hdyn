package es.makensi.hdyn.core.demo

import es.makensi.hdyn.core.detect.DetectorState
import es.makensi.hdyn.core.detect.Engine
import es.makensi.hdyn.core.detect.MemoryJournal
import es.makensi.hdyn.core.geo.Geo
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Knowledge
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Random
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.PI

/**
 * Synthetic weeks of a commuter, fed through the real [Engine]: the end-to-end test of
 * detection, classification and learning, and the debug build's demo data. Fixes come as the
 * phone would give them: sparse and vague at rest, dense while moving, none underground.
 */
object Simulator {
    sealed interface Input { val t: Long }
    data class FixIn(val fix: Fix) : Input { override val t get() = fix.t }
    data class ActIn(val e: ActivityEvent) : Input { override val t get() = e.t }

    data class P(val lat: Double, val lon: Double)

    val HOME = P(40.4300, -3.7000)
    val WORK = P(40.4650, -3.6400)
    val SHOP = P(40.4335, -3.6930)
    private val STATION_HOME = P(40.4352, -3.7012)
    private val STATION_WORK = P(40.4612, -3.6437)
    val CAR_A = listOf(HOME, P(40.4450, -3.7000), P(40.4650, -3.6800), WORK)
    val CAR_B = listOf(HOME, P(40.4300, -3.6600), P(40.4500, -3.6450), WORK)

    val RUN_SHORT = listOf(HOME, P(40.4400, -3.7010), P(40.4420, -3.6860), P(40.4310, -3.6850), HOME)
    val RUN_LONG = listOf(HOME, P(40.4450, -3.7120), P(40.4560, -3.6950), P(40.4480, -3.6720), P(40.4330, -3.6780), HOME)
    val RIDE = listOf(HOME, P(40.4600, -3.7150), P(40.4850, -3.6900), P(40.4600, -3.6700), HOME)

    enum class Way { CAR_A, CAR_B, METRO, WALK, RUN_SHORT, RUN_LONG, BIKE }

    data class Planned(val way: Way, val departure: Long, val from: P, val to: P)

    fun generate(firstDay: LocalDate, days: Int, zone: ZoneId, seed: Long = 7, sport: Boolean = false): Pair<List<Input>, List<Planned>> {
        val rnd = Random(seed)
        val out = ArrayList<Input>()
        val plan = ArrayList<Planned>()
        var at = HOME
        var t = firstDay.atStartOfDay(zone).toInstant().toEpochMilli()
        for (d in 0 until days) {
            val day = firstDay.plusDays(d.toLong())
            val legs = ArrayList<Triple<Long, P, Way>>()
            if (day.dayOfWeek.value <= 5) {
                val morning = day.atTime(LocalTime.of(7, 45)).atZone(zone).toInstant().toEpochMilli() + rnd.nextInt(45 * 60) * 1000L
                val evening = day.atTime(LocalTime.of(17, 40)).atZone(zone).toInstant().toEpochMilli() + rnd.nextInt(60 * 60) * 1000L
                val way = pickWay(rnd)
                legs += Triple(morning, WORK, way)
                legs += Triple(evening, HOME, if (way == Way.METRO) Way.METRO else pickCar(rnd))
            } else {
                val go = day.atTime(LocalTime.of(11, 0)).atZone(zone).toInstant().toEpochMilli() + rnd.nextInt(90 * 60) * 1000L
                legs += Triple(go, SHOP, Way.WALK)
                legs += Triple(go + (35 + rnd.nextInt(20)) * 60_000L, HOME, Way.WALK)
            }
            if (sport) {
                fun at(h: Int, m: Int) = day.atTime(LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli() + rnd.nextInt(20 * 60) * 1000L
                when (day.dayOfWeek) {
                    DayOfWeek.TUESDAY, DayOfWeek.THURSDAY -> legs += Triple(at(20, 0), HOME, Way.RUN_SHORT)
                    DayOfWeek.SATURDAY -> legs.add(0, Triple(at(8, 30), HOME, Way.RUN_LONG))
                    DayOfWeek.SUNDAY -> legs += Triple(at(17, 0), HOME, Way.BIKE)
                    else -> Unit
                }
            }
            for ((dep, to, way) in legs) {
                idle(out, at, t, dep, rnd)
                plan += Planned(way, dep, at, to)
                t = travel(out, at, to, way, dep, rnd, zone)
                at = to
            }
        }
        idle(out, at, t, t + 3 * 3_600_000L, rnd)
        return out.sortedBy { it.t } to plan
    }

    /** Runs inputs through the engine as the app would. */
    fun run(inputs: List<Input>, zone: ZoneId, start: Knowledge = Knowledge()): Pair<Knowledge, DetectorState> {
        val engine = Engine(MemoryJournal(), zone)
        var s = DetectorState()
        var k = start
        for (i in inputs) when (i) {
            is FixIn -> { val o = engine.onFix(s, k, i.fix); s = o.state; k = o.knowledge }
            is ActIn -> s = engine.onActivity(s, i.e)
        }
        return k to s
    }

    private fun pickWay(r: Random) = when (r.nextInt(100)) { in 0..44 -> Way.CAR_A; in 45..74 -> Way.CAR_B; else -> Way.METRO }
    private fun pickCar(r: Random) = if (r.nextInt(100) < 55) Way.CAR_A else Way.CAR_B

    /** At rest: a vague fix every ~25 minutes (the watchdog). */
    private fun idle(out: MutableList<Input>, p: P, from: Long, to: Long, r: Random) {
        var t = from + 25 * 60_000L
        while (t < to - 60_000) {
            out += FixIn(noisy(p, t, r, 25.0, 35f))
            t += (20 + r.nextInt(10)) * 60_000L
        }
    }

    private fun travel(out: MutableList<Input>, from: P, to: P, way: Way, dep: Long, r: Random, zone: ZoneId): Long {
        // Traffic builds up: nothing before 8:00 (17:50), +8 min from 8:30 (18:20).
        val rushMin = java.time.Instant.ofEpochMilli(dep).atZone(zone).let {
            val m = it.hour * 60 + it.minute
            val ramp = { from: Int -> ((m - from) / 30.0).coerceIn(0.0, 1.0) * 8 }
            if (m < 13 * 60) ramp(8 * 60) else ramp(17 * 60 + 50)
        }
        val monday = java.time.Instant.ofEpochMilli(dep).atZone(zone).dayOfWeek == DayOfWeek.MONDAY
        var t = dep
        val path = when (way) {
            Way.CAR_A -> if (from == HOME) CAR_A else CAR_A.reversed()
            Way.CAR_B -> if (from == HOME) CAR_B else CAR_B.reversed()
            else -> listOf(from, to)
        }
        when (way) {
            Way.CAR_A, Way.CAR_B -> {
                out += ActIn(ActivityEvent(t + 40_000, Activity.WALKING))
                t = move(out, listOf(path[0], offset(path[0], 40.0)), t, 1.3, r) // to the car
                out += ActIn(ActivityEvent(t + 30_000, Activity.IN_VEHICLE))
                val baseMin = if (way == Way.CAR_A) 24.0 else 20.0
                val target = (baseMin + rushMin + (if (monday) 3 else 0) + r.nextGaussian() * 1.5) * 60
                val dist = length(path)
                val stops = (dist / 450).toInt()
                val stopS = stops * 25.0
                val speed = dist / max(300.0, target - stopS)
                t = move(out, path, t, speed, r, stopEveryM = 450.0, stopS = 25)
            }
            Way.METRO -> {
                out += ActIn(ActivityEvent(t + 40_000, Activity.WALKING))
                val s1 = if (from == HOME) STATION_HOME else STATION_WORK
                val s2 = if (from == HOME) STATION_WORK else STATION_HOME
                t = move(out, listOf(from, s1), t, 1.35, r)
                val wait = (2 + r.nextInt(4)) * 60_000L
                var w = t
                while (w < t + wait) { out += FixIn(noisy(s1, w, r, 8.0, 15f)); w += 15_000 }
                t += wait
                out += ActIn(ActivityEvent(t + 60_000, Activity.IN_VEHICLE))
                t += ((15 + r.nextGaussian() * 1.2) * 60_000).toLong() // underground: no fixes at all
                out += FixIn(noisy(s2, t, r, 10.0, 30f))
                out += ActIn(ActivityEvent(t + 30_000, Activity.WALKING))
                t = move(out, listOf(s2, to), t, 1.35, r)
            }
            Way.WALK -> {
                out += ActIn(ActivityEvent(t + 40_000, Activity.WALKING))
                t = move(out, listOf(from, to), t, 1.3 + r.nextGaussian() * 0.05, r)
            }
            else -> Unit
        }
        when (way) {
            Way.RUN_SHORT, Way.RUN_LONG -> {
                out += ActIn(ActivityEvent(t + 30_000, Activity.RUNNING))
                t = move(out, if (way == Way.RUN_SHORT) RUN_SHORT else RUN_LONG, t, 2.95 + r.nextGaussian() * 0.15, r,
                    stopEveryM = if (way == Way.RUN_LONG) 900.0 else 0.0, stopS = 40) // lights
            }
            Way.BIKE -> {
                out += ActIn(ActivityEvent(t + 30_000, Activity.ON_BICYCLE))
                t = move(out, RIDE, t, 4.8 + r.nextGaussian() * 0.3, r)
            }
            else -> Unit
        }
        // Arrived: the service keeps reading until the stay is certain.
        var a = t
        while (a < t + 7 * 60_000) { out += FixIn(noisy(to, a, r, 10.0, 18f)); a += 15_000 }
        out += ActIn(ActivityEvent(t + 90_000, Activity.STILL))
        return t
    }

    private fun move(out: MutableList<Input>, path: List<P>, start: Long, mps: Double, r: Random, stopEveryM: Double = 0.0, stopS: Int = 0): Long {
        var t = start.toDouble()
        var sinceStop = 0.0
        for (i in 1 until path.size) {
            val a = path[i - 1]; val b = path[i]
            val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
            var x = 0.0
            val step = mps * 10
            while (x < d) {
                x = minOf(d, x + step)
                t += step / mps * 1000
                sinceStop += step
                val f = x / d
                val p = P(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
                out += FixIn(noisy(p, t.toLong(), r, 5.0, 10f, mps.toFloat()))
                if (stopEveryM > 0 && sinceStop >= stopEveryM) {
                    sinceStop = 0.0
                    var s = 0
                    while (s < stopS) { s += 10; t += 10_000; out += FixIn(noisy(p, t.toLong(), r, 3.0, 8f, 0f)) }
                }
            }
        }
        return t.toLong()
    }

    private fun length(path: List<P>) = path.zipWithNext { a, b -> Geo.distanceM(a.lat, a.lon, b.lat, b.lon) }.sum()

    private fun offset(p: P, m: Double) = P(p.lat + m / 111_320.0, p.lon)

    private fun noisy(p: P, t: Long, r: Random, sigmaM: Double, acc: Float, speed: Float? = null): Fix {
        val dLat = r.nextGaussian() * sigmaM / 111_320.0
        val dLon = r.nextGaussian() * sigmaM / (111_320.0 * cos(p.lat * PI / 180))
        return Fix(t, p.lat + dLat, p.lon + dLon, acc, speed)
    }
}
