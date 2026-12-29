package app.drawnway

import app.drawnway.core.Charger
import app.drawnway.core.DriveState
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import app.drawnway.nav.RoadAnswer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ElectricDetourTest {
    private fun charger(
        name: String,
        operator: String?,
    ) = NearbyPlace(name, NearbyKind.CHARGING, Point(0.0, 0.0), 100.0, 20.0, null, null, null, Charger(null, operator))

    @Test
    fun aChargerTheCarCannotUseIsNotListed() =
        runTest {
            val places = listOf(charger("Fits", "yes"), charger("Other plug", null))
            val core =
                NearbyCore(query = { null }, read = { _, _ -> places }, covers = { _, _, _ -> false })
                    .fittingCar({ ElectricCar(on = true) }) { charger, _ -> charger.operator != null }
            val read = core.read(byteArrayOf(), NearbyAsk(NearbyTarget.Charging, 0.0, null))
            assertEquals(listOf("Fits"), read?.map { it.name })
        }

    @Test
    fun headedToAChargerACalculatedRouteIsNotAskedForAgain() =
        runTest {
            var rerouted = 0
            val sent = mutableListOf<String>()
            val core = WayBackCore(request = { WayBackRequest("charger") }, take = { emptyList() }, detouring = { true })
            val reroute: suspend (Int) -> WayBackShown = {
                rerouted++
                WayBackShown()
            }
            val wayBack =
                WayBack(this, StandardTestDispatcher(testScheduler), core, MutableStateFlow(offCalculated()), reroute) {
                    sent += it
                    RoadAnswer()
                }
            wayBack.ask()
            testScheduler.advanceUntilIdle()

            assertEquals(0, rerouted)
            assertEquals(listOf("charger"), sent)
        }

    @Test
    fun aLoopBackToTheLineIsLookedForOnlyWhenNotHeadedToACharger() =
        runTest {
            var detouring = false
            val line =
                WayBackCore(
                    request = { past -> WayBackRequest("past $past") },
                    take = { emptyList() },
                    loops = { 600.0 },
                    spares = { _, _ -> true },
                    takeEither = { _, _ -> WayBackTaken(emptyList(), past = false) },
                )
            val core = line.goingTo({ detouring }) { it }
            assertEquals("past 600.0", core.request(600.0)?.around)
            assertEquals(600.0, core.loops(byteArrayOf()))
            assertEquals(true, core.spares(byteArrayOf(), byteArrayOf()))
            assertEquals(false, core.takeEither(byteArrayOf(), byteArrayOf()).past)

            detouring = true
            assertEquals(null, core.loops(byteArrayOf()))
        }

    private fun offCalculated(): DriveState? =
        DriveState(
            position = Point(0.0, 0.0),
            bearingDeg = 0.0,
            speedKph = 40.0,
            remainingM = 1_000.0,
            timeLeftS = null,
            next = null,
            turnTowardDeg = 90.0,
            speeding = false,
            camera = null,
            zone = null,
            ahead = null,
            offRoute = true,
            offRouteByM = 80.0,
            confident = true,
            reroutes = true,
        )
}
