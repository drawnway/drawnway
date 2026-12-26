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
internal fun List<TripStart>.frequentPlaces(saved: List<PlacePin>): List<FrequentPlace> {
    val groups = mutableListOf<MutableList<TripTarget.Place>>()
    for (target in map { it.target }.filterIsInstance<TripTarget.Place>()) {
        val same = groups.firstOrNull { it.first().isSameAs(target) }
        if (same == null) groups += mutableListOf(target) else same += target
    }
    return groups
        .filter { group -> group.size >= FREQUENT_TRIPS && saved.none { group.first().isSameAs(TripTarget.Place(it)) } }
        // The newest is the first of its group. A trip to a point of the map may have had no name.
        .map { group -> FrequentPlace((group.firstOrNull { it.pin.name != null } ?: group.first()).pin, group.size) }
        .sortedByDescending { it.trips }
        .take(MOST_FREQUENT)
}

/** The starts with none to [place]. */
internal fun List<TripStart>.withoutPlace(place: PlacePin): List<TripStart> = filterNot { it.target.isSameAs(TripTarget.Place(place)) }
