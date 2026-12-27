package es.makensi.hdyn.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Every release's notes, as bundled with the app ("Novedades", from znhr): [entries] newest first, up to the version installed.
 * Read from `changelog.json` = {"<versionName>": {"es": …, "en": …}} — one entry that does not parse is left out, never all.
 */
object Changelog {
    /** One version's notes ([notes]: language → text). */
    data class Entry(val version: String, val notes: Map<String, String>) {
        /** The text in [lang], else English, else any. */
        fun text(lang: String): String = notes[lang] ?: notes["en"] ?: notes.values.firstOrNull().orEmpty()
    }

    /** [json]'s versions, newest first, none newer than [installed] (a versionName; its "-debug" suffix aside). */
    fun parse(json: String, installed: String): List<Entry> {
        val root = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return emptyList()
        val top = order(installed.removeSuffix("-debug"))
        return root.mapNotNull { (version, v) ->
            val notes = runCatching { (v as JsonObject).mapValues { (it.value as JsonPrimitive).content } }.getOrNull()
                ?.filterValues { it.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Entry(version, notes)
        }.filter { order(it.version) <= top }
            .sortedWith { a, b -> order(b.version).compareTo(order(a.version)) }
    }

    /** "0.12.17-alpha" → a sortable key (its numbers; a missing or odd part counts as 0). */
    private fun order(version: String) = Key(version.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 })

    private class Key(val parts: List<Int>) : Comparable<Key> {
        override fun compareTo(other: Key): Int {
            for (i in 0 until maxOf(parts.size, other.parts.size)) {
                val c = (parts.getOrNull(i) ?: 0).compareTo(other.parts.getOrNull(i) ?: 0)
                if (c != 0) return c
            }
            return 0
        }
    }
}
