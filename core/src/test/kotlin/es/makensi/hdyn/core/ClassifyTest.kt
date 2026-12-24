package es.makensi.hdyn.core

import es.makensi.hdyn.core.detect.TripBuilder
import es.makensi.hdyn.core.model.Knowledge
import es.makensi.hdyn.core.model.KnowledgeOps
import es.makensi.hdyn.core.model.Leg
import es.makensi.hdyn.core.model.Mode
import es.makensi.hdyn.core.model.Reason
import es.makensi.hdyn.core.model.Trip
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ClassifyTest {
    private fun legs(vararg l: Triple<Mode, Int, Int>): List<Leg> { // mode, minutes, metres
        var t = 0
        return l.map { (m, min, d) -> Leg(m, t, t + min * 60, d).also { t += min * 60 } }
    }
    private fun mode(l: List<Leg>) = TripBuilder.dominantMode(TripBuilder.classify(l).first)

    /** Seen on a phone (0.1.8): six hours of motorway with three breaks was "public transport". */
    private val drive = legs(
        Triple(Mode.VEHICLE, 90, 130_000), Triple(Mode.WALK, 2, 90), Triple(Mode.WAIT, 6, 0), Triple(Mode.VEHICLE, 120, 190_000),
        Triple(Mode.WAIT, 5, 0), Triple(Mode.VEHICLE, 65, 80_000),
    ).mapIndexed { i, l -> if (i == 0) l.copy(gapS = 900) else l }

    @Test
    fun `a long drive with breaks and lost positions is a car`() = assertEquals(Mode.CAR, mode(drive))

    @Test
    fun `a car held up on the way is still a car`() =
        assertEquals(Mode.CAR, mode(legs(Triple(Mode.VEHICLE, 10, 6_000), Triple(Mode.WAIT, 5, 0), Triple(Mode.VEHICLE, 12, 7_000))))

    @Test
    fun `the metro and a long train ride with a change are still public transport`() {
        val metro = legs(Triple(Mode.WALK, 6, 450), Triple(Mode.WAIT, 3, 0), Triple(Mode.VEHICLE, 12, 7_000), Triple(Mode.WALK, 3, 150), Triple(Mode.VEHICLE, 8, 4_000))
        assertEquals(Mode.TRANSIT, mode(metro))
        val dark = legs(Triple(Mode.WALK, 3, 200), Triple(Mode.VEHICLE, 15, 8_000)).map { if (it.isVehicle) it.copy(gapS = 600) else it }
        assertEquals(Mode.TRANSIT, mode(dark))
        val train = legs(Triple(Mode.WALK, 5, 400), Triple(Mode.WAIT, 10, 0), Triple(Mode.VEHICLE, 100, 200_000), Triple(Mode.WALK, 6, 450), Triple(Mode.VEHICLE, 10, 5_000))
        assertEquals(Mode.TRANSIT, mode(train))
    }

    @Test
    fun `stored trips are judged again, but the user's word stays`() {
        val t = Trip("a", 0, 288 * 60_000L, fromLat = 40.0, fromLon = -3.0, toLat = 42.0, toLon = -3.0, distanceM = 400_000, track = "",
            legs = drive.map { if (it.isVehicle) it.copy(mode = Mode.TRANSIT) else it }, mode = Mode.TRANSIT, reasons = listOf(Reason.TRANSFER))
        val k = KnowledgeOps.reclassifyVehicles(Knowledge(trips = listOf(t, t.copy(id = "b", modeByUser = Mode.TRANSIT))))
        assertEquals(listOf(Mode.CAR, Mode.TRANSIT), k.trips.map { it.effectiveMode })
        assertEquals(k, KnowledgeOps.reclassifyVehicles(k))
    }
}
