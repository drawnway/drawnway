package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ChoiceTitleTest {
    @Test
    fun routesWithNoReasonAreToldApartByTheirRoad() {
        val titles = listOf("Rua Cubatão", "Avenida Paulista").map { toldBy("", it, "Another way", alone = false) }

        assertEquals(listOf(ToldBy("Rua Cubatão", null), ToldBy("Avenida Paulista", null)), titles)
    }

    @Test
    fun aReasonIsTheTitleAndTheRoadStaysUnderIt() {
        assertEquals(ToldBy("Fastest", "Rua Cubatão"), toldBy("Fastest", "Rua Cubatão", "Another way", alone = false))
    }

    @Test
    fun aRouteWithNeitherIsAnotherWayAndTheOnlyOneHasNoTitle() {
        assertEquals(ToldBy("Another way", null), toldBy("", null, "Another way", alone = false))
        assertEquals(ToldBy("", "Rua Cubatão"), toldBy("", "Rua Cubatão", "Another way", alone = true))
    }
}
