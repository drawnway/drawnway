package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteOptions
import app.drawnway.core.VehicleKind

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

/** [check] with what is [kept] of the map rules added, when there is any. */
internal suspend fun CheckCore.adding(
    file: DrivenFile,
    check: RouteCheck,
    kept: String?,
    options: RouteOptions,
): RouteCheck = if (kept == null) check else withRules(file, check, kept, options)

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

/** Whether the map still has something to be asked about the route that was checked so. */
internal fun RouteCheck.lacksRules(options: RouteOptions): Boolean = !turnsChecked || (options.isSized && !sizeChecked)
