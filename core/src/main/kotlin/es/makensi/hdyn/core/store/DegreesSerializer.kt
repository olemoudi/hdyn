package es.makensi.hdyn.core.store

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.math.roundToLong

/**
 * Latitude or longitude, written with 5 decimals (~1 m, what a track keeps). As a plain Double it took 15, which are
 * noise: they do not compress, and were 30 % of the knowledge file. Reads any number, so older files need nothing.
 */
object DegreesSerializer : KSerializer<Double> {
    override val descriptor = PrimitiveSerialDescriptor("Degrees", PrimitiveKind.DOUBLE)
    fun round(v: Double): Double = if (v.isFinite()) (v * 1e5).roundToLong() / 1e5 else v
    override fun serialize(encoder: Encoder, value: Double) = encoder.encodeDouble(round(value))
    override fun deserialize(decoder: Decoder): Double = decoder.decodeDouble()
}
