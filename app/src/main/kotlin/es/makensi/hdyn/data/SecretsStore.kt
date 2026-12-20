package es.makensi.hdyn.data

import android.content.Context
import es.makensi.hdyn.diag.DiagLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * The few secrets HDYN keeps: the GitHub token (updates + the encrypted backup) and the backup passphrase.
 * Stored in SharedPreferences "hdyn_secrets" as SecretBox ciphertexts (AES-GCM under a non-exportable
 * AndroidKeyStore key). Never backed up by Android (data_extraction_rules excludes everything).
 */
class SecretsStore(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("hdyn_secrets", Context.MODE_PRIVATE)

    /** Decrypted values by ciphertext: a Keystore decrypt per read is an IPC. */
    private val plain = ConcurrentHashMap<String, String>()

    /** Ciphertexts that failed to decrypt, and when: retried after [RETRY_DECRYPT_MS], not on every read. */
    private val undecryptable = ConcurrentHashMap<String, Long>()

    private val _changes = MutableStateFlow(0)
    /** Bumps on any change: the UI and the backup scheduler re-read on it. */
    val changes: StateFlow<Int> = _changes

    fun githubToken(): String? = get(GITHUB_TOKEN)
    fun setGithubToken(v: String?) = set(GITHUB_TOKEN, v, compact = true)

    fun backupPassphrase(): String? = get(BACKUP_PASSPHRASE)
    /** A passphrase keeps its inner spaces (only its ends are trimmed): it is typed, not pasted from a site. */
    fun setBackupPassphrase(v: String?) = set(BACKUP_PASSPHRASE, v, compact = false)

    /** Values already decrypted, for the diagnostic log's redaction: never decrypts, so it can never recurse. */
    fun decryptedValues(): List<String> = plain.values.toList()

    private fun get(name: String): String? {
        val ct = prefs.getString(name, null) ?: return null
        plain[ct]?.let { return it }
        val failedAt = undecryptable[ct]
        if (failedAt != null && System.currentTimeMillis() - failedAt < RETRY_DECRYPT_MS) return null
        return SecretBox.decrypt(ct)?.also { plain[ct] = it; undecryptable.remove(ct) }
            ?: run { undecryptable[ct] = System.currentTimeMillis(); null }
    }

    private fun set(name: String, value: String?, compact: Boolean) {
        // Tokens never contain spaces: a paste with a line break, NBSP or zero-width character would fail later.
        val v = if (compact) value.orEmpty().filterNot { it.isWhitespace() || it in INVISIBLE }
        else value.orEmpty().trim()
        try {
            val e = prefs.edit()
            if (v.isEmpty()) e.remove(name) else e.putString(name, SecretBox.encrypt(v).also { plain[it] = v })
            e.apply()
            _changes.value += 1
        } catch (t: Exception) {
            DiagLog.e("Secrets", "could not store $name", t)
            throw t
        }
    }

    private companion object {
        const val GITHUB_TOKEN = "github_token"
        const val BACKUP_PASSPHRASE = "backup_passphrase"
        const val RETRY_DECRYPT_MS = 5 * 60_000L
        const val INVISIBLE = "\u200B\u200C\u200D\u2060\uFEFF\u00A0"
    }
}
