package app.drawnway

import app.drawnway.core.Point
import java.util.Locale
import kotlin.math.abs

/** How many places a trip was started to are remembered. */
internal const val MAX_RECENT = 5

/** Stands for no id in the stored text, where every line has one. */
private const val NO_ID = "-"

/** Two points closer than this are the same place: it is about a tenth of a meter. */
private const val SAME_PLACE_DEG = 0.000_001

/** The recent places with one more as the newest. A place is there once, and the oldest goes. */
internal fun recentWith(
    recent: List<PlacePin>,
    place: PlacePin,
): List<PlacePin> = (listOf(place) + recent.filterNot { samePlace(it.point, place.point) }).take(MAX_RECENT)

internal fun recentWithout(
    recent: List<PlacePin>,
    place: PlacePin,
): List<PlacePin> = recent.filterNot { samePlace(it.point, place.point) }

/**
 * The place a trip on [route] goes to, by road or with no road known. Null for a line the driver
 * brought, which has no place at its end, and for a demonstration.
 */
internal fun UiState.placeGoneTo(route: LoadedRoute): PlacePin? {
    val byRoad = if (route.calculated && !demo) copy(route = route).planNow()?.destination else null
    val place = route.toPlace?.let { point -> PlacePin(point, route.name.takeIf { it != placeText(point) }) } ?: byRoad
    // The way back to the vehicle is no place the driver went to: it has its own row.
    // Nor is the way to where the tracker saw it: that position is not kept on the device.
    val vehicle = listOfNotNull(parked, tracker.car?.point)
    return place?.takeIf { gone -> vehicle.none { samePlace(it, gone.point) } }
}

/** The recent places to offer: one that is saved is already on the list above them. */
internal fun recentToOffer(
    recent: List<PlacePin>,
    saved: List<PlacePin>,
): List<PlacePin> = recent.filter { place -> saved.none { samePlace(it.point, place.point) } }

internal fun encodeRecent(recent: List<PlacePin>): String = encodePlaces(recent.map { it.copy(id = it.id ?: NO_ID) })

internal fun decodeRecent(text: String): List<PlacePin> =
    decodePlaces(text).map { if (it.id == NO_ID) it.copy(id = null) else it }.take(MAX_RECENT)

/** The saved place at a point, so that a link to a place the driver named shows under its name. */
internal fun savedAt(
    saved: List<PlacePin>,
    point: Point,
): PlacePin? = saved.firstOrNull { samePlace(it.point, point) }

internal fun samePlace(
    one: Point,
    other: Point,
): Boolean = abs(one.lat - other.lat) < SAME_PLACE_DEG && abs(one.lng - other.lng) < SAME_PLACE_DEG

/** A point as the request for guidance to it that this app reads, as other navigation apps do. */
internal fun guidanceAddress(point: Point): String = String.format(Locale.ROOT, "google.navigation:q=%.6f,%.6f", point.lat, point.lng)

/** Whether all that is open is a place to go to, not started for or arrived at: it can give way. */
internal fun UiState.holdsOnlyAPlace(): Boolean = route?.toPlace != null && (phase == Phase.Ready || phase == Phase.Arrived)
