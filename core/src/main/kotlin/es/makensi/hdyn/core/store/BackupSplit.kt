package es.makensi.hdyn.core.store

import es.makensi.hdyn.core.model.Knowledge
import java.time.Instant
import java.time.ZoneId

/**
 * A backup in pieces, so the user's GitHub repository does not grow by the whole file every day: every
 * upload of an encrypted file stays in the repository's history, and ciphertext does not delta-compress.
 * The main piece holds the places, names and the current year's trips (it changes daily); each closed
 * calendar year is an archive of its trips, which changes only at New Year ([Retention] follows calendar
 * years) or when the user edits an old trip. [join] puts them back together.
 */
object BackupSplit {
    data class Parts(val main: Knowledge, val archives: Map<Int, Knowledge>)

    fun split(k: Knowledge, now: Long, zone: ZoneId): Parts {
        val year = Instant.ofEpochMilli(now).atZone(zone).year
        val byYear = k.trips.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).year }
        val archives = byYear.filterKeys { it < year }.mapValues { (_, trips) -> Knowledge(trips = trips) }
        return Parts(main = k.copy(trips = k.trips.filter { Instant.ofEpochMilli(it.start).atZone(zone).year >= year }), archives = archives)
    }

    /** The main piece with its archives' trips, in time order; a trip in both (never expected) is kept once. */
    fun join(main: Knowledge, archives: Collection<Knowledge>): Knowledge {
        val seen = HashSet<String>()
        val trips = (archives.flatMap { it.trips } + main.trips).sortedBy { it.start }.filter { seen.add(it.id) }
        return main.copy(trips = trips)
    }
}
