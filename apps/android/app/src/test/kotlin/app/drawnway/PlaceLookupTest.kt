package app.drawnway

import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceLookupTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val lookup = PlaceLookup(scope)
    private val none = PlaceSearch.Found(emptyList())
    private val failed = PlaceSearch.Failed(RoadProblem.Nothing)

    private fun look(): CompletableDeferred<PlaceSearch> {
        val answer = CompletableDeferred<PlaceSearch>()
        lookup.look { answer.await() }
        scope.runCurrent()
        return answer
    }

    @Test
    fun `an answer for a text that was changed is dropped`() {
        val answer = look()
        assertTrue(lookup.searching)

        lookup.clear()
        answer.complete(none)
        scope.runCurrent()

        assertNull(lookup.found)
        assertFalse(lookup.searching)
    }

    @Test
    fun `a new search takes the place of the one under way`() {
        val first = look()
        val second = look()

        first.complete(failed)
        scope.runCurrent()
        assertTrue(lookup.searching)

        second.complete(none)
        scope.runCurrent()
        assertEquals(none, lookup.found)
        assertFalse(lookup.searching)
    }
}
