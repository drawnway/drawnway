package app.drawnway

import app.drawnway.core.MapArea
import app.drawnway.core.Point

/**
 * Where a search by name looks first: what the map shows, or the place of the device [here] when the map is too wide to
 * say a town. With neither, a street of a common name is found in any country.
 */
internal fun searchAround(
    visible: MapArea?,
    here: () -> Point?,
): Point? = visible?.middleWhenClose() ?: here()
