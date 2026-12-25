package app.drawnway

import kotlin.math.ceil

private const val MOST_ROUTES = 3
private const val ROW_DP = 48f
private const val TEXT_DP = 20f
private const val PADDING_DP = 8

/** What the widget of the home screen lists. */
internal data class WidgetContent(
    val places: List<Pair<PlaceMark, PlacePin>>,
    val routes: List<SavedRoute>,
) {
    val empty: Boolean get() = places.isEmpty() && routes.isEmpty()
}

/**
 * Home and work first, then as many of the newest routes as fit in [heightDp] at this font size.
 * A widget with no place keeps room for one route however small it is.
 */
internal fun widgetContent(
    marked: List<Pair<PlaceMark, PlacePin>>,
    saved: List<SavedRoute>,
    heightDp: Int,
    fontScale: Float,
): WidgetContent {
    val row = ceil(maxOf(ROW_DP, TEXT_DP * fontScale + PADDING_DP * 2))
    val rows = ((heightDp - PADDING_DP) / row).toInt()
    val room = if (marked.isEmpty()) rows.coerceAtLeast(1) else (rows - 1).coerceAtLeast(0)
    return WidgetContent(marked, saved.sortedByDescending { it.addedAtMillis }.take(room.coerceAtMost(MOST_ROUTES)))
}
