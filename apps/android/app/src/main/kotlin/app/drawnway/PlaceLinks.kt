package app.drawnway

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.core.net.toUri
import app.drawnway.core.MapArea
import app.drawnway.core.PlaceReadException
import app.drawnway.core.Point
import app.drawnway.ui.NearbyActions
import app.drawnway.ui.PlaceActions

private const val TAG = "Places"
private const val GEO = "geo"

/** What a navigation button in another app sends: `google.navigation:q=lat,lng`. */
private const val NAVIGATION = "google.navigation"
private val PLACE_SCHEMES = setOf(GEO, NAVIGATION)
private const val PLAIN_TEXT = "text/plain"

/** A map this many degrees across or less shows one town and what is around it. */
private const val MAX_NEAR_SPAN_DEG = 1.0

/** The second is how a voice assistant asks for a destination. */
private val PLACE_ACTIONS = setOf(Intent.ACTION_VIEW, "androidx.car.app.action.NAVIGATE")

/**
 * The place in an intent from another app, as the text the core reads: a `geo:` address a map
 * app opens, or a line of text shared from a chat. Null when the intent brings neither.
 */
internal fun placeTextOf(intent: Intent?): String? {
    // Reopened from the recent apps list, the system sends the old intent again.
    if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    return handedText(
        viewed = intent.dataString.takeIf { intent.action in PLACE_ACTIONS && intent.data?.scheme?.lowercase() in PLACE_SCHEMES },
        // Text with a style on it, as some apps share it, is not a String.
        shared = intent.getCharSequenceExtra(Intent.EXTRA_TEXT).takeIf { intent.action == Intent.ACTION_SEND && intent.type == PLAIN_TEXT },
    )
}

/** Of what an intent brought, the text to read as a place: whole characters only, and never a cut one. */
internal fun handedText(
    viewed: String?,
    shared: CharSequence?,
): String? =
    (viewed ?: shared?.takeIf { sharedRouteLink(it) == null })
        ?.trim()
        // What is kept of a text too long names no place, so it is refused when it is read.
        ?.let { if (tooLongForAPlace(it)) UNREADABLE else wholeText(it, MAX_PLACE_TEXT) }
        ?.ifBlank { null }

/**
 * Whether a text is longer than is ever read as a place. Such a text is refused whole and
 * never cut: the beginning of it could read as a place the text never named.
 */
internal fun tooLongForAPlace(text: CharSequence): Boolean = text.trim().length > MAX_PLACE_TEXT

/** Stands for a text too long to keep: it reads as no place. */
internal const val UNREADABLE = "?"

/**
 * A text from outside as the core can take it: no longer than `max`, and with no half of a
 * character that is written in two. A text cut in the middle of one cannot be handed to the core.
 */
internal fun wholeText(
    text: CharSequence,
    max: Int,
): String =
    buildString {
        val cut = text.take(max)
        var at = 0
        while (at < cut.length) {
            val one = cut[at]
            val pair = one.isHighSurrogate() && at + 1 < cut.length && cut[at + 1].isLowSurrogate()
            if (pair) {
                append(one).append(cut[at + 1])
            } else if (!one.isSurrogate()) {
                append(one)
            }
            at += if (pair) 2 else 1
        }
    }

internal fun MapArea.holds(point: Point): Boolean = point.lat in south..north && point.lng in west..east

/**
 * Where a short plus code is taken to be: the middle of the map on screen, when the map is
 * close enough for that to say which town is meant. A map of a whole country says nothing.
 */
internal fun MapArea.middleWhenClose(): Point? {
    val close = north - south in 0.0..MAX_NEAR_SPAN_DEG && east - west in 0.0..MAX_NEAR_SPAN_DEG
    return if (close) middle else null
}

/** The middle of the map on screen. */
internal val MapArea.middle: Point get() = Point((south + north) / 2, (west + east) / 2)

/** Whether the text is another app asking for guidance to a place, and not only showing one. */
internal fun asksForGuidance(text: String): Boolean = text.startsWith("$NAVIGATION:", ignoreCase = true)

/** Shows a place another app handed over, once no route is in its way. */
@Composable
internal fun HandedOverPlace(
    text: String?,
    phase: Phase,
    places: Places,
    onTaken: () -> Unit,
) {
    // What is done with the text ends its wait, here and where it is kept past this screen.
    val taken = {
        places.waiting = null
        onTaken()
    }
    LaunchedEffect(text, phase) {
        when {
            text == null || phase == Phase.Loading -> {}

            // A route file that came in the same intent may have begun to open a moment ago.
            // Then the place is kept, and this runs again when that is over.
            phase == Phase.Idle -> {
                if (places.isFree) {
                    if (places.show(text, go = asksForGuidance(text), typed = false) != null) places.notShown(read = false)
                    taken()
                }
            }

            // A text that names no place changes nothing on screen, and is not kept to be
            // read again.
            !places.names(text) -> {
                places.notShown(read = false)
                taken()
            }

            // A place that was only waiting to be started for gives way, and this runs again
            // with the screen free. A route from a file, or a trip under way, makes the place
            // wait, and says so.
            else -> {
                if (!places.makeRoom()) {
                    // Kept with the trip, which outlives this screen: when the screen is
                    // removed during a trip and opened again, the place is still waiting.
                    // It ends with the trip's service, and is never stored.
                    places.waiting = text
                    places.notShown(read = true)
                }
            }
        }
    }
}

internal fun nearbyActions(
    nearby: Nearby,
    rest: RestStops,
    roads: RoadTrips,
): NearbyActions =
    NearbyActions(
        show = nearby::show,
        pick = nearby::pick,
        focus = nearby::focus,
        close = nearby::close,
        showRest = rest::show,
        closeRest = rest::close,
        focusRest = rest::focus,
        park = roads::parkAt,
        nextLot = roads::nextLot,
        parkAtEnd = {
            roads.actions.go()
            nearby.parkOnceOpen()
        },
        stopAt = roads::stopAt,
    )

/** The search of a screen that only wants a place from it: whatever is picked goes to [pick]. */
internal fun PlaceActions.picking(
    read: (String) -> PlacePin,
    pick: (PlacePin) -> Unit,
): PlaceActions =
    PlaceActions(
        show = { text ->
            try {
                pick(read(text))
                null
            } catch (refused: PlaceReadException) {
                refused
            }
        },
        pin = {},
        find = find,
        findKept = findKept,
        showFound = { found -> pick(PlacePin(found.point, found.name, approximate = found.approximate)) },
        routeTo = {},
        open = {},
        look = pick,
        addressOf = addressOf,
        close = {},
        headFor = {},
        save = { _, _ -> },
        forget = {},
        mark = { _, _ -> },
        clearRecent = clearRecent,
        forgetRecent = forgetRecent,
        forgetParked = {},
        share = {},
        copy = {},
        openElsewhere = {},
        keepMap = {},
        allowPhoneVoice = allowPhoneVoice,
    )

/** What the screen can do with a place, with the parts only an activity can do. */
internal fun placeActions(
    activity: Activity,
    session: DriveSession,
    share: (String) -> Unit,
    areaName: () -> String,
): PlaceActions {
    val places = session.places
    return PlaceActions(
        show = places::show,
        pin = { point -> places.pin(point) },
        find = session.roads::find,
        findKept = session.roads::findKept,
        showFound = { found -> places.pin(found.point, found.name, found.approximate) },
        routeTo = session.roadTrips::routeTo,
        roads = session.roadTrips.actions,
        open = places::open,
        look = { place -> place.id?.let(places::open) ?: places.pin(place.point, place.name, place.approximate) },
        addressOf = session.roads::addressOf,
        headFor = places::headFor,
        close = places::close,
        save = places::save,
        forget = places::forget,
        mark = places::mark,
        read = places::read,
        keepAs = { mark, place -> places.keepAs(mark, place, session.state.value) },
        forgetFrequent = session.learned::forget,
        clearRecent = { places.clearRecent() },
        forgetRecent = places::clearRecent,
        forgetParked = { session.parked.set(null) },
        parkHere = session.parked::answer,
        share = { share(placeShareText(it)) },
        // Under the name of the place when it is on the map kept, and as any other area when not.
        allowPhoneVoice = { session.choose { it.copy(phoneVoice = true) } },
        keepMap = { place ->
            val shown = session.maps.visible?.holds(place.point) == true
            session.maps.downloadVisible(if (shown) place.name ?: placeText(place.point) else areaName())
        },
        copy = { place ->
            val clip = ClipData.newPlainText(place.name ?: activity.getString(R.string.place), placeText(place.point))
            activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        },
        openElsewhere = { place ->
            val view = Intent(Intent.ACTION_VIEW, geoAddress(place.point).toUri())
            // This app opens such addresses too, and it is the one being left.
            val chooser = Intent.createChooser(view, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(activity.componentName))
            try {
                activity.startActivity(chooser)
            } catch (_: ActivityNotFoundException) {
                Log.i(TAG, "No app on this device opens a place")
            }
        },
    )
}
