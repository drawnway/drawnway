package app.drawnway

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Tells of a planned drive when its alarm comes, and sets the alarms again after a restart or an update. */
class PlanReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            ACTION_PLAN_DUE -> {
                val id = intent.data?.schemeSpecificPart
                readPlans(context).firstOrNull { it.id == id }?.let { postNotice(context, it) }
            }

            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val now = System.currentTimeMillis()
                readPlans(context).forEach { scheduleNotice(context, it, now) }
            }
        }
    }
}
