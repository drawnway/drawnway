package app.drawnway

import android.net.Uri
import app.drawnway.core.RouteLinkException
import app.drawnway.core.readRouteLink
import app.drawnway.core.routeLink
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The app's own scheme, as in the manifest. The core writes the links with the same base.
private const val LINK_SCHEME = "drawnway"
private const val LINK_HOST = "route"

private val LINK_IN_TEXT = Regex("$LINK_SCHEME://$LINK_HOST[^\\s]*")

/** The route link in a text shared from a chat, where a link of the app's own cannot be tapped. */
internal fun sharedRouteLink(text: CharSequence?): String? = text?.let { LINK_IN_TEXT.find(it)?.value }

internal fun isRouteLink(
    scheme: String?,
    host: String?,
): Boolean = scheme == LINK_SCHEME && host == LINK_HOST

/** What another app handed over, ready to open. */
internal sealed interface Handed {
    class Route(
        val source: RouteSource,
    ) : Handed

    class Unread(
        val problem: Problem,
    ) : Handed
}

/** A link is read here into its route file, which is then checked like any other file. */
internal fun handed(uri: Uri): Handed =
    if (!isRouteLink(uri.scheme, uri.host)) {
        Handed.Route(RouteSource.Picked(uri))
    } else {
        try {
            Handed.Route(RouteSource.Fetched(readRouteLink(uri.toString().let { wholeText(it, it.length) }).gpx))
        } catch (_: RouteLinkException.NewerVersion) {
            Handed.Unread(Problem.LinkNewer)
        } catch (_: RouteLinkException) {
            Handed.Unread(Problem.LinkUnreadable)
        }
    }

/** Hands a saved route to [send] as a link. [tooLong] is told when the line does not fit one. */
internal suspend fun shareRouteLink(
    session: DriveSession,
    id: String,
    send: (String) -> Unit,
    tooLong: () -> Unit,
    work: CoroutineDispatcher = Dispatchers.Default,
) {
    val saved = session.shelf.inUse(id)
    if (saved == null) {
        session.startFailed(Problem.Other)
        return
    }
    val (entry, bytes) = saved
    try {
        send(withContext(work) { routeLink(bytes.direct(), entry.title) })
    } catch (_: RouteLinkException.TooLong) {
        tooLong()
    } catch (_: RouteLinkException) {
        session.startFailed(Problem.Other)
    }
}
