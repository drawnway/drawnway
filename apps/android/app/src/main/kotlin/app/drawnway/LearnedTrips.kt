package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

private const val STORE = "learned_trips"
private const val KEY = "started"
private const val FIELDS = 5
private const val REVERSED = "r"

/** Trips on this many days make a habit. */
internal const val HABIT_DAYS = 5

/** A habit given up is forgotten after these days. */
private const val HABIT_LIFE_DAYS = 60L

/** How far from the usual time of day a trip still counts as the same habit. */
private const val HABIT_MINUTES = 45
private const val MINUTES_IN_HOUR = 60
private const val MINUTES_IN_DAY = 24 * MINUTES_IN_HOUR

/** Two places this near are one: a calculated route ends on the road, not on the door. */
private const val SAME_PLACE_M = 150.0

internal const val STARTS_KEPT = 400

/** What a trip was on: a route of the library, or the way to a place. */
sealed interface TripTarget {
    data class Route(
        val id: String,
        val reversed: Boolean,
    ) : TripTarget

    data class Place(
        val pin: PlacePin,
    ) : TripTarget
}

/** A trip that started, at the [day] and [minute] of the driver's own clock. */
data class TripStart(
    val day: LocalDate,
    val minute: Int,
    val target: TripTarget,
)

internal fun startedAt(
    target: TripTarget,
    at: LocalDateTime,
) = TripStart(at.toLocalDate(), at.hour * MINUTES_IN_HOUR + at.minute, target)

/** The usual trip to offer now. Null for one refused today, and for a route no longer in the library. */
internal fun UiState.usualTrip(now: LocalDateTime): TripTarget? {
    val offered = preferences.learnTrips && resumable == null && usualRefused != now.toLocalDate()
    return tripStarts
        .takeIf { offered }
        ?.usualAt(now)
        ?.takeIf { target -> target !is TripTarget.Route || saved.any { it.id == target.id } }
}

/** What a trip on this route is remembered by. Null for one with nothing to open again. */
internal fun LoadedRoute.target(): TripTarget? {
    val place = destination()
    // Each calculation is a route of its own, so what repeats is the place and not the route.
    return if (place != null) TripTarget.Place(PlacePin(place, name).withStreet(endStreet)) else id?.let { TripTarget.Route(it, reversed) }
}

/**
 * The trip the driver usually starts about [now]: one made on [HABIT_DAYS] days or more of the
 * same kind, at about this time. Null when there is none, or when it was already made today.
 */
internal fun List<TripStart>.usualAt(now: LocalDateTime): TripTarget? {
    val here = startedAt(TripTarget.Route("", reversed = false), now)
    val near =
        filter { start ->
            start.day.kind() == here.day.kind() &&
                start.day >= here.day.minusDays(HABIT_LIFE_DAYS) &&
                minutesApart(start.minute, here.minute) <= HABIT_MINUTES
        }
    val habits =
        near.map { it.target }.fold(emptyList<TripTarget>()) { known, target -> if (known.any(target::isSameAs)) known else known + target }
    val days = habits.associateWith { habit -> near.filter { it.target.isSameAs(habit) }.map { it.day }.toSet() }
    return days
        .filterValues { it.size >= HABIT_DAYS && here.day !in it }
        .maxByOrNull { it.value.size }
        ?.key
}

/** The days of work are alike. Saturday and Sunday each have their own trips. */
private fun LocalDate.kind(): DayOfWeek = dayOfWeek.takeIf { it >= DayOfWeek.SATURDAY } ?: DayOfWeek.MONDAY

/** The short way round midnight. */
private fun minutesApart(
    one: Int,
    other: Int,
): Int = abs(one - other).let { minOf(it, MINUTES_IN_DAY - it) }

internal fun TripTarget.isSameAs(other: TripTarget): Boolean =
    when (this) {
        is TripTarget.Route -> this == other
        is TripTarget.Place -> other is TripTarget.Place && metersBetween(pin.point, other.pin.point) <= SAME_PLACE_M
    }

internal fun encodeStarts(starts: List<TripStart>): String = starts.joinToString("\n", transform = ::lineOf)

private fun lineOf(start: TripStart): String {
    val what =
        when (val target = start.target) {
            is TripTarget.Route -> listOf(target.id, if (target.reversed) REVERSED else "", "")
            is TripTarget.Place -> listOf("", encodeTripPlace(target.pin.point), cleanName(target.pin.name.orEmpty()).orEmpty())
        }
    // Only a place told by its street has one more field.
    val street = (start.target as? TripTarget.Place)?.pin?.street
    return (listOf(start.day.toEpochDay(), start.minute) + what + listOfNotNull(street)).joinToString("\t")
}

/** The starts of a stored text. A damaged line is left out. */
internal fun decodeStarts(text: String?): List<TripStart> =
    text
        .orEmpty()
        .lineSequence()
        .mapNotNull(::startOf)
        .take(STARTS_KEPT)
        .toList()

private fun startOf(line: String): TripStart? {
    val fields = line.split('\t', limit = FIELDS)
    if (fields.size != FIELDS) return null
    val (day, minute, id, more, told) = fields
    val name = told.substringBefore('\t')
    val street = told.substringAfter('\t', "").ifEmpty { null }
    val target =
        if (id.isEmpty()) {
            decodeTripPlace(more, name)?.let {
                TripTarget.Place(it.withStreet(street))
            }
        } else {
            TripTarget.Route(id, more == REVERSED)
        }
    val date = day.toLongOrNull()?.takeIf { it in 0..LocalDate.MAX.toEpochDay() }?.let(LocalDate::ofEpochDay)
    val at = minute.toIntOrNull()?.takeIf { it in 0 until MINUTES_IN_DAY }
    return if (target == null || date == null || at == null) null else TripStart(date, at, target)
}

/** The trips started, for the ones the driver repeats. Kept on the device only, until wiped. */
internal class LearnedTrips(
    context: Context,
    private val state: MutableStateFlow<UiState>,
    private val wallClock: () -> Long,
) {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    fun load() {
        val starts = decodeStarts(store.getString(KEY, null))
        state.update { it.copy(tripStarts = starts) }
    }

    fun started(route: LoadedRoute) {
        if (!state.value.preferences.learnTrips) return
        // The way back to the vehicle, or to where the tracker saw it, is no habit.
        val point = route.toPlace
        val car = with(state.value) { listOfNotNull(parked, tracker.car?.point) }
        if (point != null && point in car) return
        val target = route.target() ?: return
        val start = startedAt(target, LocalDateTime.ofInstant(Instant.ofEpochMilli(wallClock()), ZoneId.systemDefault()))
        change { (listOf(start) + it).take(STARTS_KEPT) }
    }

    fun forget() = change { emptyList() }

    fun forget(place: PlacePin) = change { it.withoutPlace(place) }

    /** One at a time: a trip can start from the car while the list is wiped on the phone. */
    @Synchronized
    private fun change(how: (List<TripStart>) -> List<TripStart>) {
        val starts = how(state.value.tripStarts)
        store.edit { if (starts.isEmpty()) remove(KEY) else putString(KEY, encodeStarts(starts)) }
        state.update { it.copy(tripStarts = starts) }
    }
}
