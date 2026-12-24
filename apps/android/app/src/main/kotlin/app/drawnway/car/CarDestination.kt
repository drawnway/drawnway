package app.drawnway.car

import java.net.URLDecoder

private const val SCHEME = "geo:"
private const val QUERY = "q="
private val COORDINATES = Regex("""\s*-?\d+(\.\d+)?\s*,\s*-?\d+(\.\d+)?\s*(\(.*\))?""")
private val NOWHERE = Regex("""0(\.0+)?,0(\.0+)?""")

/** Longer than this is no address anyone said. */
private const val MAX_QUERY = 200

/** Where a navigation request from the car or a voice assistant asks to go. */
internal sealed interface CarDestination {
    /** A point, as the address the app reads places from. */
    data class At(
        val address: String,
    ) : CarDestination

    /** A name or an address to search for. */
    data class Named(
        val query: String,
    ) : CarDestination
}

/** Reads "geo:lat,lng" and "geo:0,0?q=...", the two forms the car library defines. */
internal fun carDestination(uri: String): CarDestination? {
    if (!uri.startsWith(SCHEME, ignoreCase = true)) return null
    val rest = uri.substring(SCHEME.length)
    val query =
        rest
            .substringAfter('?', "")
            .split('&')
            .firstOrNull { it.startsWith(QUERY) }
            ?.let { decoded(it.removePrefix(QUERY)) }
            ?.trim()
            .orEmpty()
    val at = rest.substringBefore('?').substringBefore(';')
    return when {
        query.isNotEmpty() && COORDINATES.matches(query) -> CarDestination.At(SCHEME + query.substringBefore('(').replace(" ", ""))
        query.isNotEmpty() -> CarDestination.Named(query.take(MAX_QUERY))
        COORDINATES.matches(at) && !NOWHERE.matches(at) -> CarDestination.At(SCHEME + at)
        else -> null
    }
}

/** A text that is not properly encoded is taken as it came. */
private fun decoded(text: String): String =
    try {
        URLDecoder.decode(text, "UTF-8")
    } catch (_: IllegalArgumentException) {
        text
    }
