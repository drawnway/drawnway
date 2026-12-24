package app.drawnway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RestStopsTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val route = LoadedRoute(name = "Loop", lengthMeters = 1_000.0, turns = 0, line = emptyList())
    private val state = MutableStateFlow(UiState(route = route))
    private var query: String? = "ask"
    private var answer: ByteArray? = null
    private val from = mutableListOf<Double>()

    private fun show() {
        val core =
            RestCore(
                query = {
                    from += it
                    query
                },
                read = { _, _ -> emptyList() },
            )
        RestStops(state, scope, NearbyOutside(ask = { answer }, remaining = { 400.0 }), core).show()
        scope.runCurrent()
    }

    @Test
    fun `the way still ahead is asked about`() {
        answer = byteArrayOf(1)
        show()
        assertEquals(listOf(600.0), from)
        assertEquals(false, state.value.rest.failed)
    }

    @Test
    fun `no answer is a failure, and nothing left to ask about is an empty list`() {
        show()
        assertEquals(true, state.value.rest.failed)

        query = null
        show()
        assertEquals(false, state.value.rest.failed)
        assertEquals(false, state.value.rest.asking)
    }
}
