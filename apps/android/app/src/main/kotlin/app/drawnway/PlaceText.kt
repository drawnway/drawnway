package app.drawnway

import app.drawnway.core.Point
import java.util.Locale

/** A point as people read it. Five decimals are about a meter. */
internal fun placeText(point: Point): String = String.format(Locale.ROOT, "%.5f, %.5f", point.lat, point.lng)

/** A point as the address other apps on the device open. */
internal fun geoAddress(point: Point): String = String.format(Locale.ROOT, "geo:%.6f,%.6f", point.lat, point.lng)

/** A point as a link anyone can open, and that this app reads back into the same point. */
internal fun placeLink(point: Point): String =
    String.format(Locale.ROOT, "https://www.openstreetmap.org/?mlat=%1$.5f&mlon=%2$.5f#map=16/%1$.5f/%2$.5f", point.lat, point.lng)

/** What goes to another app when a place is shared: its name, where it is, and a link. */
internal fun placeShareText(place: PlacePin): String =
    listOfNotNull(place.name, placeText(place.point), placeLink(place.point)).joinToString("\n")
