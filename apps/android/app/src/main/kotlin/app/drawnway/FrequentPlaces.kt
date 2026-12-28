package app.drawnway

/** Trips to a place from which it is one the driver goes to often. */
private const val FREQUENT_TRIPS = 5
private const val MOST_FREQUENT = 3

/** A place many trips were started to, and how many. */
internal data class FrequentPlace(
    val place: PlacePin,
    val trips: Int,
)

/** The places the driver goes to most, the most visited first. One that is [saved] has its own button already. */
internal fun List<TripStart>.frequentPlaces(saved: List<PlacePin>): List<FrequentPlace> =
    placeGroups()
        .filter { group -> group.size >= FREQUENT_TRIPS && saved.none { group.first().target.isSameAs(TripTarget.Place(it)) } }
        // Where it is stays that of the first, which the group was made around. Some trips to it may have had no name.
        .map { group ->
            val pins = group.map { (it.target as TripTarget.Place).pin }
            val place =
                PlacePin(pins.first().point, pins.firstNotNullOfOrNull { it.name }).withStreet(pins.firstNotNullOfOrNull { it.street })
            FrequentPlace(place, group.size)
        }.sortedByDescending { it.trips }
        .take(MOST_FREQUENT)

/** The starts with none of the trips counted for a frequent [place]. */
internal fun List<TripStart>.withoutPlace(place: PlacePin): List<TripStart> {
    val counted = placeGroups().filter { it.pin().point == place.point }.flatten()
    return filterNot { start -> counted.any { it === start } }
}

/** The trips to places, those to one place together. Each is in one group, made around its first. */
private fun List<TripStart>.placeGroups(): List<List<TripStart>> {
    val groups = mutableListOf<MutableList<TripStart>>()
    for (start in this) {
        if (start.target !is TripTarget.Place) continue
        val same = groups.firstOrNull { it.first().target.isSameAs(start.target) }
        if (same == null) groups += mutableListOf(start) else same += start
    }
    return groups
}

private fun List<TripStart>.pin(): PlacePin = (first().target as TripTarget.Place).pin
