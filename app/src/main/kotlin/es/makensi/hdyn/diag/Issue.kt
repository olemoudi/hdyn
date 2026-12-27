package es.makensi.hdyn.diag

import es.makensi.hdyn.tracking.Permissions
import android.app.ActivityManager
import android.content.Context
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import es.makensi.hdyn.AppContainer
import es.makensi.hdyn.data.StorageProblems
import java.util.concurrent.TimeUnit

/**
 * What keeps HDYN from doing its job and only the user can fix, the worst first (znhr's "your alerts cannot reach you").
 * Missing permissions and location off have their own card. Shown on Home, never notified: HDYN is quiet.
 */
enum class Issue {
    /** What was learnt could not be read and waits aside. */
    UNREADABLE,
    STORAGE_FULL,
    /** Android's "Restricted" battery setting: nothing runs with the app closed. */
    RESTRICTED,
    /** The automatic backup has been failing for days. */
    BACKUP,
    /** Android takes the permissions of an app that is not opened for months, and HDYN is one not to open. */
    UNUSED,
    /** No position for a day or more: trips are missing. */
    GAP;

    /** The state of things, apart from how it is read. */
    data class Signals(
        val unreadable: Boolean = false,
        val storageFull: Boolean = false,
        val restricted: Boolean = false,
        val backupOn: Boolean = false,
        val backupError: String? = null,
        val lastBackupAt: Long = 0,
        val unusedRestrictions: Boolean = false,
        val gap: Boolean = false,
        val paused: Boolean = false,
    )

    companion object {
        const val BACKUP_LATE_MS = 3 * 86_400_000L
        const val GAP_MS = 24 * 3_600_000L
        private const val LOW_BYTES = 20L * 1024 * 1024

        fun first(s: Signals, hidden: Set<String>, now: Long): Issue? = entries.firstOrNull { i ->
            i.name !in hidden && when (i) {
                UNREADABLE -> s.unreadable
                STORAGE_FULL -> s.storageFull
                RESTRICTED -> s.restricted && !s.paused
                BACKUP -> s.backupOn && s.backupError != null && now - s.lastBackupAt > BACKUP_LATE_MS
                UNUSED -> s.unusedRestrictions && !s.paused
                GAP -> s.gap && !s.paused
            }
        }

        /** Asks Android (≤ 2 s): call off the main thread. */
        fun read(c: AppContainer): Signals {
            val ctx: Context = c.app
            val st = c.settings.value
            return Signals(
                unreadable = c.knowledge.hasUnreadable(),
                storageFull = StorageProblems.fullAtMs.value > 0 && ctx.filesDir.usableSpace < LOW_BYTES,
                restricted = runCatching { ctx.getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrDefault(false),
                backupOn = st.autoBackup && st.backupRepo.isNotBlank(),
                backupError = st.lastBackupError,
                lastBackupAt = st.lastBackupAt,
                // Once the setup card is through: one thing asked at a time.
                unusedRestrictions = Permissions.canTrack(ctx) && Permissions.batteryExempt(ctx) && runCatching {
                    PackageManagerCompat.getUnusedAppRestrictionsStatus(ctx).get(2, TimeUnit.SECONDS) in setOf(
                        UnusedAppRestrictionsConstants.API_30_BACKPORT, UnusedAppRestrictionsConstants.API_30, UnusedAppRestrictionsConstants.API_31,
                    )
                }.getOrDefault(false),
                gap = c.gap.value != null,
                paused = st.trackingPaused,
            )
        }
    }
}
