package app.drawnway

import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedException
import app.drawnway.core.RefusedHours
import app.drawnway.core.refusedHolds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.ZoneId

private const val MINUTE_MS = 60_000L

/** Whether these hours hold. Ones the core does not take hold always: better a detour than a street refused. */
internal fun nativeHoursHold(
    hours: RefusedHours,
    now: LocalWeekTime,
): Boolean =
    try {
        refusedHolds(hours, now.weekday, now.minute)
    } catch (_: RefusedException) {
        true
    }

/** The entries that hold at other hours than [now]. */
internal fun List<RefusedEntry>.outsideHours(
    now: LocalWeekTime,
    hold: (RefusedHours, LocalWeekTime) -> Boolean = ::nativeHoursHold,
): Set<UInt> = filter { entry -> entry.hours?.let { !hold(it, now) } == true }.map { it.id }.toSet()

/** The time where the phone is, now and as each minute begins. */
internal fun everyMinute(wallClock: () -> Long = System::currentTimeMillis): Flow<LocalWeekTime> =
    flow {
        while (true) {
            emit(localWeekTime(wallClock(), ZoneId.systemDefault()))
            // Read again: what was done with it took its time.
            delay(MINUTE_MS - wallClock() % MINUTE_MS)
        }
    }

/** Follows the clock, so that a place refused at night is refused from the minute its hours begin. */
internal suspend fun followHours(
    state: MutableStateFlow<UiState>,
    wallClock: () -> Long = System::currentTimeMillis,
    hold: (RefusedHours, LocalWeekTime) -> Boolean = ::nativeHoursHold,
) {
    combine(state.map { it.refused }.distinctUntilChanged(), everyMinute(wallClock)) { refused, now -> refused.outsideHours(now, hold) }
        .distinctUntilChanged()
        .collect { outside -> state.update { it.copy(outsideHours = outside) } }
}
