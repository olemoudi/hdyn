package es.makensi.hdyn.net

import es.makensi.hdyn.core.geo.GeoLinks
import es.makensi.hdyn.diag.DiagLog
import es.makensi.hdyn.util.runCatchingCancellable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * Turns a map app's short link (`maps.app.goo.gl/…`) into a point by reading its redirects, one hop
 * at a time, without ever loading a page. Only on an explicit share by the user; the only party that
 * learns anything is the one that made the link (Google), which already knows the point. The log
 * gets hosts and hop counts, never the URLs.
 */
object ShortLinks {
    private const val MAX_HOPS = 6

    private val client by lazy { Http.client.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    sealed interface Outcome {
        data class Found(val point: GeoLinks.Point) : Outcome
        /** The link led somewhere without coordinates (a business page by name, say). */
        data object NoCoordinates : Outcome
        data object Unreachable : Outcome
    }

    suspend fun resolve(url: String): Outcome {
        if (!GeoLinks.isShortLink(url)) return Outcome.NoCoordinates
        var current = url.toHttpUrlOrNull() ?: return Outcome.NoCoordinates
        repeat(MAX_HOPS) { hop ->
            val res = runCatchingCancellable {
                client.newCall(Request.Builder().url(current).get().build()).await().use { it.code to it.header("Location") }
            }.getOrElse {
                DiagLog.w("Places", "short link unreachable at hop $hop host=${current.host}: ${it.javaClass.simpleName}")
                return Outcome.Unreachable
            }
            val next = res.second?.let { current.resolve(it) }
            if (res.first !in 300..399 || next == null) {
                DiagLog.i("Places", "short link ended at hop $hop host=${current.host} status=${res.first} without coordinates")
                return Outcome.NoCoordinates
            }
            if (!next.isHttps) return Outcome.NoCoordinates
            GeoLinks.point(next.toString())?.let {
                DiagLog.i("Places", "short link resolved in ${hop + 1} hops via ${next.host}")
                return Outcome.Found(it)
            }
            current = next
        }
        DiagLog.i("Places", "short link: too many redirects")
        return Outcome.NoCoordinates
    }
}
