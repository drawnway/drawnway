package app.drawnway

import app.drawnway.core.Point
import java.text.Normalizer
import java.util.Locale

/** The most matches of the device shown while typing. */
private const val MAX_LOCAL = 8
private val MARKS = Regex("\\p{Mn}+")

/** Something kept on the device that the typed text names. */
internal sealed interface LocalMatch {
    val name: String

    /** The coordinates it is known by, which are not shown when its street is. */
    val spot: String

    data class Kept(
        val place: PlacePin,
        /** Saved by the driver, and not only driven to. */
        val saved: Boolean,
        val awayM: Double?,
    ) : LocalMatch {
        override val name get() = place.title
        override val spot get() = if (place.street == null) "" else placeText(place.point)
    }

    data class Route(
        val route: SavedRoute,
        override val name: String,
    ) : LocalMatch {
        override val spot get() = route.name.takeIf { it != name }.orEmpty()
    }
}

/** The text as it is compared: no accents, no case. "São" is found by "sao". */
internal fun plainText(text: String): String {
    val apart = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
    return apart.replace(MARKS, "").lowercase(Locale.ROOT)
}

/**
 * What the device itself knows by the text typed, found with no network: the saved places, the
 * ones driven to and the routes. A name that begins with the text goes first, then the nearest.
 * With nothing typed, the places alone. With none that has the text, those spelt close to it.
 */
internal fun localMatches(
    text: String,
    state: UiState,
    here: Point?,
): List<LocalMatch> {
    val wanted = plainText(text)
    val away = { point: Point -> here?.let { metersApart(it, point) } }
    val places =
        state.places.map { LocalMatch.Kept(it, saved = true, away(it.point)) } +
            recentToOffer(state.recent, state.places).map { LocalMatch.Kept(it, saved = false, away(it.point)) }
    if (wanted.isEmpty()) return places.take(MAX_LOCAL)
    val routes = state.ownRoutes.mapNotNull { route -> route.title?.let { LocalMatch.Route(route, it) } }
    val named = (places + routes).map { it to plainText(it.name) }
    // A name typed right hides those that are only close to it.
    val right = named.filter { (match, name) -> wanted in name || wanted in plainText(match.spot) }
    return right
        .ifEmpty { named.filter { (_, name) -> isCloseTo(wanted, name) } }
        .sortedWith(
            compareBy(
                { (_, name) -> !name.startsWith(wanted) },
                { (match, _) -> (match as? LocalMatch.Kept)?.awayM ?: Double.MAX_VALUE },
            ),
        ).map { (match, _) -> match }
        .take(MAX_LOCAL)
}
