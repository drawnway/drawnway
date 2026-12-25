package app.drawnway

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

private const val TAG = "PlannedDrives"
private const val FILE = "planned.tsv"

/**
 * The drives planned, in one small file in the app's private storage, and the alarm of each.
 * Used from the main thread only.
 */
internal class PlannedDrives(
    context: Context,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, FILE)
    private val _plans = MutableStateFlow(currentPlans(readPlans(appContext), wallClock()))
    val plans: StateFlow<List<PlannedDrive>> = _plans.asStateFlow()

    init {
        // The system drops the alarms of an app that is force stopped. Opened again, it sets them.
        val now = wallClock()
        _plans.value.filter { it.noticeAtMillis > now }.forEach { scheduleNotice(appContext, it, now) }
    }

    /** Keeps a plan and sets its alarm. False when it cannot be kept. */
    fun add(plan: PlannedDrive): Boolean {
        val others = currentPlans(_plans.value.filter { it.id != plan.id }, wallClock())
        if (others.size >= MAX_PLANS) return false
        val next = currentPlans(others + plan, wallClock())
        if (next.none { it.id == plan.id } || !write(next)) return false
        scheduleNotice(appContext, plan, wallClock())
        return true
    }

    fun delete(id: String) {
        if (write(_plans.value.filter { it.id != id })) cancelNotice(appContext, id)
    }

    /** Drops the plans of a route that was deleted: their notice would open nothing. */
    fun forgetRoute(id: String) = _plans.value.filter { it.routeId == id }.forEach { delete(it.id) }

    private fun write(plans: List<PlannedDrive>): Boolean =
        try {
            file.writeAtomically(encodePlans(plans).toByteArray())
            _plans.value = plans
            true
        } catch (e: IOException) {
            Log.w(TAG, "The planned drives could not be written (${e.javaClass.simpleName})")
            false
        }
}

/** The plans kept on this device. A file that cannot be read shows as none. */
internal fun readPlans(context: Context): List<PlannedDrive> {
    val file = File(context.filesDir, FILE)
    return try {
        if (file.exists()) decodePlans(file.readText()) else emptyList()
    } catch (e: IOException) {
        Log.w(TAG, "The planned drives could not be read (${e.javaClass.simpleName})")
        emptyList()
    }
}
