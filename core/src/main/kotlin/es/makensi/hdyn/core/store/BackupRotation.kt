package es.makensi.hdyn.core.store

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Which backups to keep in the user's GitHub repository: today's, one about a week old and one about a month
 * old — never more. They are release assets, not files in the repository, because every version of a file
 * stays in git history for good (and ciphertext does not delta-compress): deleting an asset really frees it.
 *
 * Each asset carries the day it was taken in its name (`hdyn-daily-2026-12-21.hdyn`) and keeps it when it is
 * promoted by renaming: when the weekly is 7 days old the previous daily becomes the weekly (so it is 1–8 days
 * old), and when the monthly is 30 days old that weekly becomes the monthly (~1–5 weeks old). Pure: the app
 * uploads the new file under a temporary name, then applies [plan].
 */
object BackupRotation {
    enum class Slot(val label: String) { DAILY("daily"), WEEKLY("weekly"), MONTHLY("monthly") }

    data class Asset(val id: Long, val name: String, val bytes: Long = 0)
    data class Snapshot(val id: Long, val slot: Slot, val date: LocalDate, val bytes: Long = 0)

    sealed interface Op {
        data class Delete(val id: Long) : Op
        data class Rename(val id: Long, val name: String) : Op
    }

    /** Under this there is little to lose. */
    const val SMALL_BYTES = 10_000L
    /** Thinning old tracks takes off a third at most, over months. */
    const val MIN_SHARE = 0.4
    const val WEEK_DAYS = 7L
    const val MONTH_DAYS = 30L
    private val NAME = Regex("""hdyn-(daily|weekly|monthly)-(\d{4}-\d{2}-\d{2})\.hdyn""")

    fun name(slot: Slot, date: LocalDate) = "hdyn-${slot.label}-$date.hdyn"
    fun uploadName(nowMs: Long) = "hdyn-upload-$nowMs.hdyn"

    fun parse(a: Asset): Snapshot? {
        val m = NAME.matchEntire(a.name) ?: return null
        val slot = Slot.entries.first { it.label == m.groupValues[1] }
        val date = runCatching { LocalDate.parse(m.groupValues[2]) }.getOrNull() ?: return null
        return Snapshot(a.id, slot, date, a.bytes)
    }

    /**
     * A backup of [bytes] would take the place of much bigger ones: a phone that lost its data, or a new one not yet
     * restored. Left alone, the rotation would replace every good backup in about five weeks.
     */
    fun wouldLose(assets: List<Asset>, bytes: Long): Boolean {
        val biggest = snapshots(assets).maxOfOrNull { it.bytes } ?: return false
        return biggest > SMALL_BYTES && bytes < biggest * MIN_SHARE
    }

    /** The snapshots to offer for a restore, newest first within daily, weekly, monthly. */
    fun snapshots(assets: List<Asset>): List<Snapshot> =
        assets.mapNotNull(::parse).sortedWith(compareBy<Snapshot> { it.slot.ordinal }.thenByDescending { it.date })

    /** After [uploadedId] (named by [uploadName]) is in the release: what to rename and delete. */
    fun plan(assets: List<Asset>, uploadedId: Long, today: LocalDate): List<Op> {
        val ops = ArrayList<Op>()
        val others = assets.filter { it.id != uploadedId }
        val parsed = others.mapNotNull { a -> parse(a)?.let { a to it } }
        // Anything that is not one of ours (an upload left by a crash, a stray) goes.
        (others - parsed.map { it.first }.toSet()).forEach { ops += Op.Delete(it.id) }
        fun newest(slot: Slot): Snapshot? {
            val all = parsed.map { it.second }.filter { it.slot == slot }.sortedByDescending { it.date }
            all.drop(1).forEach { ops += Op.Delete(it.id) } // duplicates (a crash between steps)
            return all.firstOrNull()
        }
        val daily = newest(Slot.DAILY)
        val weekly = newest(Slot.WEEKLY)
        val monthly = newest(Slot.MONTHLY)
        fun age(s: Snapshot) = ChronoUnit.DAYS.between(s.date, today)

        if (daily != null) {
            if (daily.date < today && (weekly == null || age(weekly) >= WEEK_DAYS)) {
                if (weekly != null) {
                    if (monthly == null || age(monthly) >= MONTH_DAYS) {
                        monthly?.let { ops += Op.Delete(it.id) }
                        ops += Op.Rename(weekly.id, name(Slot.MONTHLY, weekly.date))
                    } else {
                        ops += Op.Delete(weekly.id)
                    }
                }
                ops += Op.Rename(daily.id, name(Slot.WEEKLY, daily.date))
            } else {
                ops += Op.Delete(daily.id)
            }
        }
        ops += Op.Rename(uploadedId, name(Slot.DAILY, today))
        return ops
    }

    /** Applies [plan] to a list, as the server would: for tests and to know what is left. */
    fun apply(assets: List<Asset>, ops: List<Op>): List<Asset> {
        var out = assets
        for (op in ops) out = when (op) {
            is Op.Delete -> out.filterNot { it.id == op.id }
            is Op.Rename -> out.map { if (it.id == op.id) it.copy(name = op.name) else it }
        }
        return out
    }

}
