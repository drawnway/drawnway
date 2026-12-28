package app.drawnway

import app.drawnway.core.Point
import java.util.Locale

/** A point as people read it. Five decimals are about a meter. */
internal fun placeText(point: Point): String = String.format(Locale.ROOT, "%.5f, %.5f", point.lat, point.lng)

private val COORDINATES = Regex("""-?\d{1,2}\.\d{5}, -?\d{1,3}\.\d{5}( \(\d+\))?""")

/** What a route is called on the screen: [street], where it ends, when all its [name] says is a [placeText]. */
internal fun routeTitle(
    name: String?,
    street: String?,
): String? = if (street != null && name != null && COORDINATES.matches(name)) street else name

/** The place with the [street] a route to it ends on, unless it has a name of its own. */
internal fun PlacePin.withStreet(street: String?): PlacePin = if (name == null || COORDINATES.matches(name)) copy(street = street) else this

/** A point as the address other apps on the device open. */
internal fun geoAddress(point: Point): String = String.format(Locale.ROOT, "geo:%.6f,%.6f", point.lat, point.lng)

/** A point as a link anyone can open, and that this app reads back into the same point. */
internal fun placeLink(point: Point): String =
    String.format(Locale.ROOT, "https://www.openstreetmap.org/?mlat=%1$.5f&mlon=%2$.5f#map=16/%1$.5f/%2$.5f", point.lat, point.lng)

/** What goes to another app when a place is shared: its name, where it is, and a link. */
internal fun placeShareText(place: PlacePin): String =
    listOfNotNull(place.name, placeText(place.point), placeLink(place.point)).joinToString("\n")
