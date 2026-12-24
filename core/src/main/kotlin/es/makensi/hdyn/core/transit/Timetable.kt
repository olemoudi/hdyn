package es.makensi.hdyn.core.transit

import es.makensi.hdyn.core.geo.Geo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.BufferedReader
import java.io.InputStream
import java.time.DayOfWeek
import java.time.LocalDate

/** The networks compared with. Serial names are on disk. */
@Serializable
enum class TransitNet {
    @SerialName("metro") METRO,
    @SerialName("light_rail") LIGHT_RAIL,
    @SerialName("cercanias") CERCANIAS,
    @SerialName("emt") EMT,
}

/** Workdays share a timetable; Saturdays and Sundays (and holidays, which run as Sundays) have their own. */
@Serializable
enum class DayType {
    @SerialName("workday") WORKDAY,
    @SerialName("saturday") SATURDAY,
    @SerialName("sunday") SUNDAY;

    fun matches(d: LocalDate) = of(d.dayOfWeek) == this

    companion object {
        fun of(d: DayOfWeek) = when (d) { DayOfWeek.SATURDAY -> SATURDAY; DayOfWeek.SUNDAY -> SUNDAY; else -> WORKDAY }
    }
}

/**
 * Where a network publishes its timetable (GTFS, whole network, no key). [urls] in order of preference.
 * [frequencies]: its trips are patterns repeated every so often. EMT's file has that table too, but on top of
 * trips already listed one by one: expanding it would multiply the buses.
 */
class TransitFeed(val net: TransitNet, val urls: List<String>, val frequencies: Boolean = false)

object MadridTransit {
    private const val CRTM = "https://www.arcgis.com/sharing/rest/content/items"
    val FEEDS = listOf(
        // The consortium withdrew Metro's file in 2025; the public archive keeps the last one (May 2025).
        TransitFeed(TransitNet.METRO, listOf("$CRTM/5c7f2951962540d69ffe8f640d94c246/data", "https://files.mobilitydatabase.org/mdb-794/latest.zip"), frequencies = true),
        TransitFeed(TransitNet.LIGHT_RAIL, listOf("$CRTM/aaed26cc0ff64b0c947ac0bc3e033196/data", "https://files.mobilitydatabase.org/mdb-2802/latest.zip")),
        TransitFeed(TransitNet.CERCANIAS, listOf("$CRTM/1a25440bf66f499bae2657ec7fb40144/data", "https://files.mobilitydatabase.org/mdb-2720/latest.zip")),
        TransitFeed(TransitNet.EMT, listOf("https://servicios.emtmadrid.es:8443/gtfs/transitemt.zip", "https://files.mobilitydatabase.org/mdb-793/latest.zip")),
    )

    /** Cercanías' reach: a route with an end outside has nothing to compare with. */
    fun covers(lat: Double, lon: Double) = lat in 40.0..40.85 && lon in -4.3..-3.15
}

/** One day's rides between consecutive stops ("connections"), by departure, for part of the day. */
class Timetable internal constructor(
    val stopNet: Array<TransitNet>, val stopName: Array<String>, val stopLat: DoubleArray, val stopLon: DoubleArray,
    /** By trip. */
    val line: Array<String>, val tripNet: Array<TransitNet>, val repeated: BooleanArray,
    val dep: IntArray, val arr: IntArray, val from: IntArray, val to: IntArray, val trip: IntArray,
    /** Timetables already out of date, by the last day they were valid for. */
    val expired: Map<TransitNet, LocalDate>,
) {
    val size: Int get() = dep.size
}

class IntList(n: Int = 1024) {
    private var a = IntArray(n)
    var size = 0
        private set
    fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
    operator fun get(i: Int) = a[i]
}

/** Reads GTFS tables as streams, keeping only one kind of day and the seconds [fromS]..[toS] of it. */
class TimetableBuilder(private val day: DayType, private val fromS: Int, private val toS: Int, private val today: LocalDate) {
    private val stopNet = ArrayList<TransitNet>(); private val stopName = ArrayList<String>()
    private val stopLat = ArrayList<Double>(); private val stopLon = ArrayList<Double>()
    private val lines = ArrayList<String>(); private val tripNet = ArrayList<TransitNet>(); private val repeated = ArrayList<Boolean>()
    private val dep = IntList(); private val arr = IntList(); private val from = IntList(); private val to = IntList(); private val trip = IntList()
    private val expired = HashMap<TransitNet, LocalDate>()

    private class Span(val from: Int, val to: Int, val every: Int)

    /** [open] gives a table of the feed by name (`stops.txt`), or null. Returns how many trips run that day. */
    fun add(feed: TransitFeed, open: (String) -> InputStream?): Int {
        val lineOf = HashMap<String, String>()
        table(open("routes.txt") ?: throw IllegalArgumentException("no routes")) { r -> lineOf[r["route_id"]] = r["route_short_name"].ifEmpty { r["route_long_name"] } }
        val tripsOf = HashMap<String, Int>()
        val service = HashMap<String, String>(); val lineByTrip = HashMap<String, String>()
        table(open("trips.txt") ?: throw IllegalArgumentException("no trips")) { r ->
            val s = r["service_id"].intern()
            service[r["trip_id"]] = s
            lineByTrip[r["trip_id"]] = lineOf[r["route_id"]] ?: ""
            tripsOf.merge(s, 1, Int::plus)
        }
        val running = running(feed.net, open, tripsOf)
        service.values.retainAll(running)

        val stopAt = HashMap<String, Int>()
        table(open("stops.txt") ?: throw IllegalArgumentException("no stops")) { r ->
            val lat = r["stop_lat"].toDoubleOrNull(); val lon = r["stop_lon"].toDoubleOrNull()
            if (lat == null || lon == null || r["location_type"].let { it.isNotEmpty() && it != "0" }) return@table
            stopAt[r["stop_id"]] = stopNet.size
            stopNet += feed.net; stopName += tidy(r["stop_name"]); stopLat += lat; stopLon += lon
        }
        val spans = HashMap<String, MutableList<Span>>()
        if (feed.frequencies) open("frequencies.txt")?.let { f ->
            table(f) { r ->
                val a = seconds(r["start_time"]); val b = seconds(r["end_time"]); val h = r["headway_secs"].toIntOrNull() ?: 0
                if (a >= 0 && b > a && h >= 30 && r["trip_id"] in service) spans.getOrPut(r["trip_id"]) { ArrayList() } += Span(a, b, h)
            }
        }

        // A trip's halts: gathered, put in order, and turned into rides. Files list a trip's halts together.
        class Halts { val seq = IntList(64); val stop = IntList(64); val arr = IntList(64); val dep = IntList(64) }
        var id = ""; var h: Halts? = null
        fun flush() {
            val x = h ?: return
            h = null
            val order = (0 until x.seq.size).sortedBy { x.seq[it] }
            if (order.size < 2) return
            val first = x.dep[order[0]]
            val name = lineByTrip[id] ?: ""
            fun ride(shift: Int, rep: Boolean) {
                var t = -1
                for (i in 1 until order.size) {
                    val a = order[i - 1]; val b = order[i]
                    val d = x.dep[a] + shift; val e = x.arr[b] + shift
                    if (d < fromS || d > toS || e < d) continue
                    if (t < 0) { t = lines.size; lines += name; tripNet += feed.net; repeated += rep }
                    dep.add(d); arr.add(e); from.add(x.stop[a]); to.add(x.stop[b]); trip.add(t)
                }
            }
            val every = spans[id]
            if (every == null) ride(0, false)
            else for (s in every) { var t = s.from; while (t < s.to) { ride(t - first, true); t += s.every } }
        }
        var active = false
        table(open("stop_times.txt") ?: throw IllegalArgumentException("no stop times")) { r ->
            if (!r.same("trip_id", id)) {
                flush()
                id = r["trip_id"]
                active = id in service
                if (active) h = Halts()
            }
            if (!active) return@table
            val s = stopAt[r["stop_id"]] ?: return@table
            val a = seconds(r["arrival_time"]); val d = seconds(r["departure_time"])
            if (a < 0 && d < 0) return@table // times between the main halts may be left out
            val x = h!!
            x.seq.add(r["stop_sequence"].toIntOrNull() ?: x.seq.size); x.stop.add(s); x.arr.add(if (a < 0) d else a); x.dep.add(if (d < 0) a else d)
        }
        flush()
        return service.size
    }

    /** The services of an ordinary day of this kind: the one with most trips, so a holiday is not taken for normal. */
    private fun running(net: TransitNet, open: (String) -> InputStream?, trips: Map<String, Int>): Set<String> {
        class Cal(val days: Set<DayOfWeek>, val from: LocalDate, val to: LocalDate)
        val cal = HashMap<String, Cal>()
        val plus = HashMap<LocalDate, MutableSet<String>>(); val minus = HashMap<LocalDate, MutableSet<String>>()
        open("calendar.txt")?.let { f ->
            table(f) { r ->
                val a = date(r["start_date"]); val b = date(r["end_date"])
                if (a != null && b != null) cal[r["service_id"]] = Cal(DayOfWeek.entries.filter { r[it.name.lowercase()] == "1" }.toSet(), a, b)
            }
        }
        open("calendar_dates.txt")?.let { f ->
            table(f) { r -> date(r["date"])?.let { d -> (if (r["exception_type"] == "1") plus else minus).getOrPut(d) { HashSet() } += r["service_id"] } }
        }
        val last = (cal.values.map { it.to } + if (cal.isEmpty()) plus.keys else emptySet()).maxOrNull() ?: throw IllegalArgumentException("no calendar")
        fun on(d: LocalDate): Set<String> =
            cal.filterValues { d.dayOfWeek in it.days && d >= it.from && d <= it.to }.keys + plus[d].orEmpty() - minus[d].orEmpty()
        fun best(days: List<LocalDate>) = days.filter(day::matches).map(::on).maxByOrNull { s -> s.sumOf { trips[it] ?: 0 } }?.takeIf { s -> s.any { it in trips } }
        if (last < today) expired[net] = last
        return best((0L..21L).map { today.plusDays(it) }) ?: best((0L..40L).map { last.minusDays(it) }) ?: emptySet()
    }

    fun build(): Timetable {
        val order = LongArray(dep.size) { (dep[it].toLong() shl 32) or it.toLong() }.apply { sort() }
        fun pick(l: IntList) = IntArray(order.size) { l[order[it].toInt()] }
        return Timetable(
            stopNet.toTypedArray(), stopName.toTypedArray(), stopLat.toDoubleArray(), stopLon.toDoubleArray(),
            lines.toTypedArray(), tripNet.toTypedArray(), repeated.toBooleanArray(),
            pick(dep), pick(arr), pick(from), pick(to), pick(trip), expired,
        )
    }

    /** A row of a table; fields by column name, blank when missing. */
    private class Row(header: List<String>) {
        private val col = header.withIndex().associate { it.value to it.index }
        private var line = ""
        private val at = IntArray(header.size + 1)
        private var n = 0
        private var quoted: List<String>? = null

        fun set(l: String) {
            line = l
            quoted = if ('"' in l) split(l) else null
            if (quoted != null) return
            n = 0; at[0] = 0
            for (i in l.indices) if (l[i] == ',') { if (++n >= at.size) return; at[n] = i + 1 }
            if (++n < at.size) at[n] = l.length + 1
        }

        operator fun get(name: String): String {
            val c = col[name] ?: return ""
            quoted?.let { return it.getOrElse(c) { "" }.trim() }
            return if (c >= n) "" else line.substring(at[c], at[c + 1] - 1).trim()
        }

        /** Whether a field is [v], without making a string of it: millions of rows repeat the trip above. */
        fun same(name: String, v: String): Boolean {
            val c = col[name] ?: return false
            if (quoted != null || v.isEmpty() || c >= n) return get(name) == v
            return at[c + 1] - 1 - at[c] == v.length && line.startsWith(v, at[c])
        }

        private fun split(l: String): List<String> {
            val out = ArrayList<String>(); val sb = StringBuilder(); var q = false; var i = 0
            while (i < l.length) {
                val ch = l[i]
                when {
                    ch == '"' && q && l.getOrNull(i + 1) == '"' -> { sb.append('"'); i++ }
                    ch == '"' -> q = !q
                    ch == ',' && !q -> { out += sb.toString(); sb.setLength(0) }
                    else -> sb.append(ch)
                }
                i++
            }
            out += sb.toString()
            return out
        }
    }

    private fun table(s: InputStream, each: (Row) -> Unit) = BufferedReader(s.reader(), 1 shl 16).use { r ->
        val header = r.readLine()?.removePrefix("\uFEFF") ?: return@use
        val row = Row(header.split(',').map { it.trim().trim('"') })
        var rows = 0
        while (true) {
            val l = r.readLine() ?: break
            if (++rows > MAX_ROWS) throw IllegalArgumentException("table too long")
            if (l.isBlank()) continue
            row.set(l); each(row)
        }
    }

    companion object {
        private const val MAX_ROWS = 8_000_000

        /** `7:05:00` → seconds; past 24:00 is the small hours of the same service day. -1 when blank. */
        internal fun seconds(s: String): Int {
            val p = s.split(':')
            if (p.size < 2) return -1
            val h = p[0].trim().toIntOrNull() ?: return -1; val m = p[1].toIntOrNull() ?: return -1
            return h * 3600 + m * 60 + (p.getOrNull(2)?.toIntOrNull() ?: 0)
        }

        private fun date(s: String): LocalDate? =
            if (s.length != 8) null else runCatching { LocalDate.of(s.substring(0, 4).toInt(), s.substring(4, 6).toInt(), s.substring(6).toInt()) }.getOrNull()

        private val SMALL = setOf("de", "del", "la", "las", "los", "el", "y", "a", "en")

        /** PLAZA DE CASTILLA → Plaza de Castilla. */
        internal fun tidy(name: String): String {
            val n = name.trim().replace(Regex("\\s+"), " ")
            if (n.any { it.isLowerCase() }) return n
            return n.lowercase().split(' ').mapIndexed { i, w ->
                if (i > 0 && w in SMALL) w else Regex("(^|[-./(])(\\p{L})").replace(w) { it.value.uppercase() }
            }.joinToString(" ")
        }
    }
}

/** Metres on foot between two points of a city, from the straight line. */
internal fun walkM(lat1: Double, lon1: Double, lat2: Double, lon2: Double) = Geo.distanceM(lat1, lon1, lat2, lon2) * 1.25
