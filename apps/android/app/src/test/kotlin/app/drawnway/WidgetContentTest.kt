package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetContentTest {
    private val home = PlaceMark.Home to PlacePin(Point(-23.5614, -46.6559), id = "h")
    private val saved = (1..5).map { SavedRoute("$it", "Route $it", 1_000.0, 2, addedAtMillis = it.toLong()) }

    private fun ids(content: WidgetContent) = content.routes.map { it.id }

    @Test
    fun `a tall widget lists the places and the three newest routes`() {
        val content = widgetContent(listOf(home), saved.shuffled(), heightDp = 250, fontScale = 1f)
        assertEquals(listOf(home), content.places)
        assertEquals(listOf("5", "4", "3"), ids(content))
    }

    @Test
    fun `a widget one row high keeps the places, or one route with none`() {
        assertEquals(emptyList<String>(), ids(widgetContent(listOf(home), saved, heightDp = 56, fontScale = 1f)))
        assertEquals(listOf("5"), ids(widgetContent(emptyList(), saved, heightDp = 40, fontScale = 1f)))
    }

    @Test
    fun `larger text fits fewer routes`() {
        assertEquals(2, widgetContent(listOf(home), saved, heightDp = 160, fontScale = 1f).routes.size)
        assertEquals(1, widgetContent(listOf(home), saved, heightDp = 160, fontScale = 2f).routes.size)
    }

    @Test
    fun `an empty library with no places is the empty state`() {
        assertTrue(widgetContent(emptyList(), emptyList(), heightDp = 110, fontScale = 1f).empty)
    }
}
