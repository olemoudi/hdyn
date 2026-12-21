package es.makensi.hdyn.core.store

import es.makensi.hdyn.core.model.Knowledge
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * What a backup holds: the knowledge and the app's settings (as opaque JSON, never secrets:
 * no token, no passphrase). Gzipped JSON before encryption.
 */
@Serializable
data class BackupPayload(
    val format: Int = 1,
    val createdAt: Long,
    val appVersion: String,
    val knowledge: Knowledge,
    val settings: JsonElement? = null,
    /** Closed years whose trips are in separate archive files next to this one ([BackupSplit]). */
    val archives: List<Int> = emptyList(),
    /** Steps per day ("2026-12-21" → steps), counted by the phone's step sensor. */
    val steps: Map<String, Long> = emptyMap(),
) {
    fun encode(): ByteArray = KnowledgeCodec.gzip(KnowledgeCodec.json.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8))

    companion object {
        fun decode(b: ByteArray): BackupPayload {
            val p = KnowledgeCodec.json.decodeFromString(serializer(), String(KnowledgeCodec.gunzip(b), Charsets.UTF_8))
            require(p.knowledge.version <= Knowledge.VERSION) { "backup from a newer HDYN" }
            return p
        }
    }
}
