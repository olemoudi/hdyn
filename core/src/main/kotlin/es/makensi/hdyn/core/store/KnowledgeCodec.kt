package es.makensi.hdyn.core.store

import es.makensi.hdyn.core.model.Knowledge
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The knowledge file: gzipped JSON. Defaults are left out (most fields of most trips are
 * defaults) and unknown keys are ignored, so a field added later needs no migration and an
 * older build reads a newer file. A [Knowledge.version] newer than this build is refused.
 */
object KnowledgeCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
        coerceInputValues = true
    }

    fun encode(k: Knowledge): ByteArray = gzip(json.encodeToString(Knowledge.serializer(), k).toByteArray(Charsets.UTF_8))

    fun decode(bytes: ByteArray): Knowledge {
        val k = json.decodeFromString(Knowledge.serializer(), String(gunzip(bytes), Charsets.UTF_8))
        require(k.version <= Knowledge.VERSION) { "knowledge version ${k.version} is newer than this app (${Knowledge.VERSION})" }
        return k
    }

    /** As tight as gzip gets: written once a trip, copied to GitHub every day. */
    fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o ->
        object : GZIPOutputStream(o) { init { def.setLevel(Deflater.BEST_COMPRESSION) } }.use { it.write(b) }
    }.toByteArray()

    fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }
}
