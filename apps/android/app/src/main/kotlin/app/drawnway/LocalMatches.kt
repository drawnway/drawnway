package app.drawnway

import app.drawnway.core.Point
import java.text.Normalizer
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot

/** The most matches of the device shown while typing. */
private const val MAX_LOCAL = 8
private const val METERS_PER_DEGREE = 111_195.0
private const val HALF_TURN = 180.0
private const val TURN = 360.0
private val MARKS = Regex("\\p{Mn}+")

/** Something kept on the device that the typed text names. */
internal sealed interface LocalMatch {
    val name: String

    data class Kept(
        val place: PlacePin,
        /** Saved by the driver, and not only driven to. */
        val saved: Boolean,
        val awayM: Double?,
    ) : LocalMatch {
        override val name get() = place.name ?: placeText(place.point)
    }

    data class Route(
        val route: SavedRoute,
        override val name: String,
    ) : LocalMatch
}

/** The text as it is compared: no accents, no case. "São" is found by "sao". */
internal fun plainText(text: String): String {
    val apart = Normalizer.normalize(text.trim(), Normalizer.Form.NFD)
    return apart.replace(MARKS, "").lowercase(Locale.ROOT)
}

/** Meters between two places, good to a percent for the distance shown beside a name. */
internal fun metersApart(
    a: Point,
    b: Point,
): Double {
    val turns = (b.lng - a.lng + TURN + HALF_TURN) % TURN - HALF_TURN
    val east = turns * cos(Math.toRadians((a.lat + b.lat) / 2))
    return hypot(east, b.lat - a.lat) * METERS_PER_DEGREE
}

/**
 * What the device itself knows by the text typed, found with no network: the saved places, the
 * ones driven to and the routes. A name that begins with the text goes first, then the nearest.
 * With nothing typed, the places alone.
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
    val routes = state.saved.mapNotNull { route -> route.name?.let { LocalMatch.Route(route, it) } }
    return (places + routes)
        .map { it to plainText(it.name) }
        .filter { (_, name) -> wanted in name }
        .sortedWith(
            compareBy(
                { (_, name) -> !name.startsWith(wanted) },
                { (match, _) -> (match as? LocalMatch.Kept)?.awayM ?: Double.MAX_VALUE },
            ),
        ).map { (match, _) -> match }
        .take(MAX_LOCAL)
}
