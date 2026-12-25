package app.drawnway

import app.drawnway.core.Point
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val MAX_ADDRESS = 2_048
private const val MAX_TOKEN = 4_096
private const val MINUTE_MS = 60_000L
private const val MINUTES_IN_HOUR = 60
private const val HOURS_IN_DAY = 24

/** A device of the driver's account on their tracker server. */
data class TrackerDevice(
    val id: Long,
    val name: String,
)

/** Where the tracker last said the vehicle was. The last one is kept on this device, until it is put away. */
data class Sighting(
    val point: Point,
    /** By the clock of the tracker, in milliseconds since 1970. */
    val seenAtMs: Long,
    val speedKph: Double? = null,
)

/** Why the tracker gave nothing. */
enum class TrackerProblem {
    BadAddress,
    BadToken,
    Unreachable,
    TokenRefused,
    BadAnswer,
    NoDevices,
    NoPosition,
    Storage,
}

/** The driver's own tracker server, as the screen shows it. The token is never part of it. */
data class TrackerState(
    /** The address that passed a check, or null before one did. */
    val server: String? = null,
    /** The device that is the driver's vehicle, once picked. */
    val device: TrackerDevice? = null,
    /** What a check listed, to pick from. */
    val devices: List<TrackerDevice> = emptyList(),
    val busy: Boolean = false,
    val problem: TrackerProblem? = null,
    val car: Sighting? = null,
) {
    val ready: Boolean get() = server != null && device != null

    fun asking(): TrackerState = copy(busy = true, problem = null)

    fun failed(problem: TrackerProblem): TrackerState = copy(busy = false, problem = problem)

    /** A check passed. What was picked and seen belongs to the account before it. */
    fun listed(
        server: String,
        devices: List<TrackerDevice>,
    ): TrackerState = TrackerState(server = server, devices = devices)

    fun picked(device: TrackerDevice): TrackerState = copy(device = device, problem = null, car = null)

    fun saw(car: Sighting): TrackerState = copy(busy = false, problem = null, car = car)

    fun dismissed(): TrackerState = copy(car = null, problem = null)
}

/**
 * The address typed for the server, or null when it cannot be used. Only HTTPS: the token
 * goes with every request. An address typed with no scheme is taken as HTTPS.
 */
internal fun trackerAddress(typed: String): HttpUrl? {
    val text = typed.trim()
    val full = if ("://" in text) text else "https://$text"
    val url = full.takeIf { text.isNotEmpty() && text.length <= MAX_ADDRESS }?.toHttpUrlOrNull()
    return url?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
}

/** The token as it can be sent in a header, or null. Checked so that no error ever quotes it. */
internal fun trackerToken(typed: String): String? =
    typed.trim().takeIf { token -> token.length in 1..MAX_TOKEN && token.all { it in '!'..'~' } }

/** How long ago the vehicle was seen, in the unit the screen writes. */
sealed interface SightingAge {
    data object Now : SightingAge

    data class Minutes(
        val count: Int,
    ) : SightingAge

    data class Hours(
        val count: Int,
    ) : SightingAge

    /** A day or more: the position is old, and shown as such. */
    data class Days(
        val count: Int,
    ) : SightingAge
}

/** A tracker clock ahead of this device reads as now. */
internal fun sightingAge(
    seenAtMs: Long,
    nowMs: Long,
): SightingAge {
    val minutes = ((nowMs - seenAtMs) / MINUTE_MS).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val hours = minutes / MINUTES_IN_HOUR
    return when {
        minutes == 0 -> SightingAge.Now
        hours == 0 -> SightingAge.Minutes(minutes)
        hours < HOURS_IN_DAY -> SightingAge.Hours(hours)
        else -> SightingAge.Days(hours / HOURS_IN_DAY)
    }
}
