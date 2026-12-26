package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteOptions
import app.drawnway.core.VehicleKind
import java.time.ZoneId

private const val TAG = "RouteRules"

/** Whether the limits of the map are of any use: only a car can be large. */
internal val RouteOptions.isSized: Boolean get() = vehicle != null && vehicleKind == VehicleKind.CAR

/**
 * Asks the map about the banned turns and the limits of size along a route, and gives what to keep
 * of the answer. Null with no answer: the check then says that they were not looked at.
 */
internal suspend fun CheckCore.askRules(
    file: DrivenFile,
    ask: suspend (String) -> ByteArray?,
    options: RouteOptions,
): String? =
    try {
        rulesQuery(file, options)?.let { ask(it) }?.let { rulesKept(file, it, options) }
    } catch (e: CoreException) {
        Log.w(TAG, "The answer about the turns and limits was refused (${e.javaClass.simpleName})")
        null
    }

/** The check of what is on the device, or null when it cannot be read: the screen then says that the route was not checked. */
internal suspend fun CheckCore.readKnown(
    file: DrivenFile,
    kept: ByteArray?,
    answer: ByteArray?,
    refused: List<RefusedEntry>,
): RouteCheck? =
    try {
        if (kept == null && answer != null) read(file, answer, refused) else readKept(file, kept, refused)
    } catch (_: CoreException) {
        null
    }

/** The closed roads brought anew, unless those [known] are new enough. None while driving. */
internal suspend fun CheckCore.newerHours(
    file: DrivenFile,
    services: CheckServices,
    known: ClosedFiles?,
    driving: Boolean,
): ClosedFiles? = if (driving || known?.fresh == true) null else hoursOf(file, services, ask = true)

/** The files of the closed roads along a route, or null when they are not known. */
internal suspend fun CheckCore.hoursOf(
    file: DrivenFile,
    services: CheckServices,
    ask: Boolean,
): ClosedFiles? =
    try {
        services.closedRoads(hoursTiles(file), ask)
    } catch (e: CoreException) {
        Log.w(TAG, "The route has no tiles (${e.javaClass.simpleName})")
        null
    }

/**
 * [check] with what is [kept] of the map rules added, when there is any, and then the roads closed
 * at this hour. The files of those are the newer of the two: what was kept may be months old.
 */
internal suspend fun CheckCore.adding(
    file: DrivenFile,
    check: RouteCheck,
    kept: String?,
    options: RouteOptions,
    hours: ClosedFiles? = null,
): RouteCheck {
    // Read once: a rule that starts between the two would be told by neither.
    val at = localMoment(System.currentTimeMillis(), ZoneId.systemDefault())
    if (hours == null) return if (kept == null) check else withRules(file, check, kept, options, at)
    return try {
        val ruled = if (kept == null) check else withRules(file, check, kept, options, at, newerHours = true)
        withHours(file, ruled, hours.files, options, at)
    } catch (e: CoreException) {
        Log.w(TAG, "The closed roads were refused (${e.javaClass.simpleName})")
        adding(file, check, kept, options)
    }
}

/**
 * Asks the map with no tap: only with online lookups on, once for a route and its vehicle, never on
 * a trip, and never for a corrected line, whose answer would take the place of the drawn one's.
 */
internal suspend fun CheckCore.askUnbidden(
    route: LoadedRoute,
    file: DrivenFile,
    services: CheckServices,
    now: UiState,
    check: RouteCheck,
): String? {
    val options = now.preferences.routeOptions
    val may = now.preferences.onlineLookups && now.phase != Phase.Driving && services.online()
    val asks = may && route.canBeChecked() && !route.corrected && check.lacksRules(options)
    return if (asks) askRules(file, services.mapRules, options) else null
}

/** Beside the answers of the driver, so that what the map told is there with no network. */
internal suspend fun CheckServices.keepRules(
    route: LoadedRoute,
    now: UiState,
    rules: String,
) {
    val id = route.id ?: return
    val answers = now.routeCheck.of(route).asDrawn ?: KeptAsDrawn(answerMark(route, now.refused), emptyList())
    // Not written, the map is only asked again the next time the route is opened.
    val _ = keepAnswers(id, route.reversed, answers.copy(rules = rules).encode())
}

/** What may be so at some hours only. The core does not say which of them are. */
private val MAY_END = setOf(ProblemKind.CLOSED_NOW, ProblemKind.WRONG_WAY, ProblemKind.BANNED_TURN)

/** Whether what is known of [route] may change with the hour. Not while the map is being asked about it. */
internal fun RouteCheckState.dependsOnHour(route: LoadedRoute): Boolean {
    val known = of(route)
    val check = known.check?.takeUnless { known.busy } ?: return false
    return check.closingLater.isNotEmpty() || check.timedTurns > 0u || check.problems.any { it.kind in MAY_END }
}

/** Whether the map still has something to be asked about the route that was checked so. */
internal fun RouteCheck.lacksRules(options: RouteOptions): Boolean = !turnsChecked || (options.isSized && !sizeChecked)

/** Whether the corrected line was made for [refused]. One that says nothing of its list is taken to be. */
internal suspend fun CheckServices.madeFor(
    route: LoadedRoute,
    refused: List<RefusedEntry>,
    shown: RouteVersions?,
): Boolean {
    val versions = shown?.takeIf { it.routeId == route.id && it.reversed == route.reversed }
    if (versions != null) return versions.refused.isSameListAs(refused, route.line)
    val mark = route.id?.let { fixedMark(it, route.reversed) }
    return mark == null || (mark.isGoodOn(today()) && isListOf(mark, refused, route.line))
}
