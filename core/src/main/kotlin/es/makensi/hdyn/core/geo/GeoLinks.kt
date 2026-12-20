package es.makensi.hdyn.core.geo

import java.net.URI
import java.net.URLDecoder

/**
 * Reads a point out of whatever another app shares: a `geo:` URI, a map URL (Google, OpenStreetMap,
 * Apple, Bing, HERE…), or plain "40.4168, -3.7038". Pure text work, no network: a short link
 * (`maps.app.goo.gl/…`) is only recognised here, and the app resolves it by following redirects.
 */
object GeoLinks {
    sealed interface Parsed
    /** [label] is a name suggestion taken from the shared text (the place's title), if any. */
    data class Point(val lat: Double, val lon: Double, val label: String? = null) : Parsed
    data class ShortLink(val url: String, val label: String? = null) : Parsed
    data object Nothing : Parsed

    private const val NUM = """(-?\d{1,3}(?:\.\d+)?)"""
    private const val DEC = """(-?\d{1,3}\.\d+)"""

    // Most exact first: Google's data blob carries the place itself; '@' is only the camera.
    private val patterns = listOf(
        Regex("""!3d$NUM!4d$NUM"""),
        Regex("""(?i)\bgeo:$NUM,\s*$NUM"""),
        Regex("""(?i)[?&](?:q|query|ll|sll|center|destination|daddr|cp|coordinates)=(?:loc:)?$NUM\s*[,~ ]\s*$NUM"""),
        Regex("""(?i)[?&]mlat=$NUM&mlon=$NUM"""),
        Regex("""#map=\d{1,2}(?:\.\d+)?/$NUM/$NUM"""),
        Regex("""@$NUM,$NUM"""),
        // Bare coordinates: decimals required, so "3, 4" in an address is not a point.
        Regex("""(?<![\w.\-/])$DEC\s*,\s*$DEC(?![\w.])"""),
    )

    private val urlRegex = Regex("""https?://\S+""")

    fun parse(text: String?): Parsed {
        if (text.isNullOrBlank()) return Nothing
        val raw = text.trim().take(4000)
        val label = labelOf(raw)
        point(raw)?.let { return it.copy(label = it.label ?: label) }
        val short = urlRegex.findAll(raw).map { it.value.trimEnd(')', '.', ',', ';') }.firstOrNull { isShortLink(it) }
        return if (short != null) ShortLink(short, label) else Nothing
    }

    /** A point in one URL or text; used for every hop of a short link's redirects too. */
    fun point(text: String): Point? {
        val decoded = runCatching { URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrDefault(text)
        for (candidate in listOf(text, decoded)) {
            geoQuery(candidate)?.let { return it }
            for (re in patterns) {
                for (m in re.findAll(candidate)) {
                    val lat = m.groupValues[1].toDoubleOrNull() ?: continue
                    val lon = m.groupValues[2].toDoubleOrNull() ?: continue
                    if (valid(lat, lon)) return Point(lat, lon)
                }
            }
        }
        return null
    }

    fun isShortLink(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.scheme?.lowercase() != "https") return false
        return host == "maps.app.goo.gl" || (host == "goo.gl" && (uri.path ?: "").startsWith("/maps"))
    }

    /** `geo:0,0?q=40.1,-3.2(Label)`: the query holds the point and the camera is 0,0. */
    private fun geoQuery(s: String): Point? {
        val m = Regex("""(?i)\bgeo:[^?\s]*\?(?:[^\s]*&)?q=$NUM\s*,\s*$NUM(?:\s*\(([^)]*)\))?""").find(s) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        if (!valid(lat, lon)) return null
        return Point(lat, lon, m.groupValues[3].trim().takeIf { it.isNotEmpty() }?.take(40))
    }

    /** A place app usually shares "Name\nAddress\nURL": the first line that is neither a URL nor numbers. */
    private fun labelOf(text: String): String? = text.lineSequence()
        .map { it.trim().trim('"') }
        .firstOrNull { it.isNotEmpty() && !it.contains("://") && !it.startsWith("geo:", true) && it.any(Char::isLetter) }
        ?.take(40)

    private fun valid(lat: Double, lon: Double) =
        lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)
}
