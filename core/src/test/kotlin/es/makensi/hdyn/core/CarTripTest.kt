package es.makensi.hdyn.core

import es.makensi.hdyn.core.detect.OpenTrip
import es.makensi.hdyn.core.detect.StopLookup
import es.makensi.hdyn.core.detect.TripBuilder
import es.makensi.hdyn.core.model.Activity
import es.makensi.hdyn.core.model.ActivityEvent
import es.makensi.hdyn.core.model.Fix
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A long drive as a phone saw it (2026-12-23, still "public transport" in 0.1.9): the activities and their times
 * are the log's; speeds are made up around them. Out of the city at a crawl, then motorway.
 */
class CarTripTest {
    private val acts = listOf(
        0 to Activity.IN_VEHICLE, 32 to Activity.STILL, 76 to Activity.IN_VEHICLE, 216 to Activity.STILL, 230 to Activity.IN_VEHICLE, 326 to Activity.STILL,
        362 to Activity.IN_VEHICLE, 900 to Activity.WALKING, 926 to Activity.STILL, 1028 to Activity.IN_VEHICLE, 1031 to Activity.WALKING, 1070 to Activity.STILL,
        1175 to Activity.IN_VEHICLE, 1233 to Activity.STILL, 1261 to Activity.IN_VEHICLE, 1539 to Activity.STILL, 1569 to Activity.IN_VEHICLE,
    )

    /** [phases]: seconds and m/s, one after another. */
    private fun drive(vararg phases: Pair<Int, Double>, stopM: Double = 10.0): Trip {
        val fixes = ArrayList<Fix>()
        var t = 0; var m = 0.0
        for ((s, v) in phases) { val end = t + s; while (t < end) { t += 10; m += v * 10; fixes += Fix(t * 1000L, 40.4 + m / 111_320, -3.7, 6f) } }
        val last = fixes.last()
        return TripBuilder.build("t", OpenTrip(0, 60, 40.4, -3.7, seenAt = 0), last.t + 1000, last.lat, last.lon, fixes,
            acts.map { (s, a) -> ActivityEvent(s * 1000L, a) }, StopLookup { _, _ -> stopM })
    }

    @Test
    fun `a jam on the way out does not make a drive public transport`() {
        val cases = mapOf(
            "waits at the door" to drive(100 to 0.0, 260 to 7.0, 60 to 0.0, 480 to 8.0, 8000 to 30.0),
            "crawls from the door" to drive(300 to 1.8, 500 to 8.0, 100 to 0.0, 200 to 8.0, 8000 to 30.0),
            "crawls in the middle" to drive(300 to 8.0, 600 to 1.8, 100 to 0.0, 300 to 8.0, 8000 to 30.0),
            "lights by bus stops" to drive(200 to 8.0, 40 to 0.0, 200 to 8.0, 40 to 0.0, 200 to 8.0, 40 to 0.0, 200 to 8.0, 8000 to 30.0),
        )
        for ((n, t) in cases) assertEquals(Mode.CAR, t.mode, "$n: ${t.shape()}")
    }
}
