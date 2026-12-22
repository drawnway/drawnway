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
import app.drawnway.ui.PlaceActions

private const val TAG = "Places"
private const val GEO = "geo"
private const val PLAIN_TEXT = "text/plain"

/** Longer than any place written out, a link with its name included. The core reads less. */
private const val MAX_HANDED_TEXT = 512

/**
 * The place in an intent from another app, as the text the core reads: a `geo:` address a map
 * app opens, or a line of text shared from a chat. Null when the intent brings neither.
 */
internal fun placeTextOf(intent: Intent?): String? {
    // Reopened from the recent apps list, the system sends the old intent again.
    val replayed = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
    val text =
        when {
            intent == null || replayed -> null
            intent.action == Intent.ACTION_VIEW && intent.data?.scheme == GEO -> intent.dataString
            intent.action == Intent.ACTION_SEND && intent.type == PLAIN_TEXT -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }
    return text?.take(MAX_HANDED_TEXT)?.ifBlank { null }
}

/** Shows a place another app handed over, once no route is in its way. */
@Composable
internal fun HandedOverPlace(
    text: String?,
    phase: Phase,
    places: Places,
    onTaken: () -> Unit,
) {
    LaunchedEffect(text, phase) {
        when {
            text == null || phase == Phase.Loading -> {}

            phase == Phase.Idle -> {
                if (places.show(text) != null) places.unread()
                onTaken()
            }

            // A route is open or being driven. The place waits, and says so.
            else -> {
                places.waits()
            }
        }
    }
}

/** What the screen can do with a place, with the parts only an activity can do. */
internal fun placeActions(
    activity: Activity,
    places: Places,
    share: (String) -> Unit,
    keepMap: (String) -> Unit,
): PlaceActions =
    PlaceActions(
        show = places::show,
        pin = places::pin,
        open = places::open,
        close = places::close,
        save = places::save,
        forget = places::forget,
        share = { share(placeShareText(it)) },
        keepMap = { keepMap(it.name ?: placeText(it.point)) },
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
