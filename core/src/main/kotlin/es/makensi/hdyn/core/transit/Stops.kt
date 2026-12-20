package es.makensi.hdyn.core.transit

import es.makensi.hdyn.core.detect.StopLookup
import es.makensi.hdyn.core.geo.Geo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Public transport stops from OpenStreetMap, by tiles of [TILE_DEG]° (~5 × 4 km in Spain).
 * A tile is the only thing a request reveals — never a track or a place — and a tile once
 * downloaded is kept. Only used when the user allowed it.
 */
@Serializable
data class StopTile(
    val key: String,
    val fetchedAt: Long,
    /** Flattened lat,lon pairs ×1e5. */
    val coords: List<Int>,
)

object Stops {
    const val TILE_DEG = 0.05

    fun tileKey(lat: Double, lon: Double): String = "${floor(lat / TILE_DEG).toInt()}:${floor(lon / TILE_DEG).toInt()}"

    /** South, west, north, east of a tile. */
    fun bbox(key: String): DoubleArray {
        val (r, c) = key.split(':').map { it.toInt() }
        return doubleArrayOf(r * TILE_DEG, c * TILE_DEG, (r + 1) * TILE_DEG, (c + 1) * TILE_DEG)
    }

    /** Overpass QL for every bus/tram stop, platform and station (rail, metro) in a tile. */
    fun overpassQuery(key: String): String {
        val b = bbox(key)
        val bb = "${b[0]},${b[1]},${b[2]},${b[3]}"
        return """
            [out:json][timeout:25];
            (
              node["highway"="bus_stop"]($bb);
              node["public_transport"~"platform|stop_position"]($bb);
              node["railway"~"station|halt|tram_stop|subway_entrance|stop"]($bb);
            );
            out skel;
        """.trimIndent()
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun parseOverpass(key: String, body: String, now: Long): StopTile {
        val root = json.parseToJsonElement(body).jsonObject
        val elements = root["elements"] as? JsonArray ?: JsonArray(emptyList())
        val coords = ArrayList<Int>()
        for (e in elements) {
            val o = e as? JsonObject ?: continue
            val lat = o["lat"]?.jsonPrimitive?.double ?: continue
            val lon = o["lon"]?.jsonPrimitive?.double ?: continue
            coords += (lat * 1e5).roundToInt(); coords += (lon * 1e5).roundToInt()
        }
        return StopTile(key, now, coords)
    }

    /** A lookup over downloaded tiles; null where no tile covers the point (unknown ≠ no stop). */
    fun lookup(tiles: Map<String, StopTile>): StopLookup = StopLookup { lat, lon ->
        val tile = tiles[tileKey(lat, lon)] ?: return@StopLookup null
        val near = listOf(tile) + neighbours(tileKey(lat, lon)).mapNotNull { tiles[it] }
        var best = Double.MAX_VALUE
        for (t in near) {
            var i = 0
            while (i + 1 < t.coords.size) {
                val d = Geo.distanceM(lat, lon, t.coords[i] / 1e5, t.coords[i + 1] / 1e5)
                if (d < best) best = d
                i += 2
            }
        }
        if (tile.coords.isEmpty() && best == Double.MAX_VALUE) 10_000.0 else best
    }

    private fun neighbours(key: String): List<String> {
        val (r, c) = key.split(':').map { it.toInt() }
        return (-1..1).flatMap { dr -> (-1..1).map { dc -> "${r + dr}:${c + dc}" } }.filter { it != key }
    }
}
