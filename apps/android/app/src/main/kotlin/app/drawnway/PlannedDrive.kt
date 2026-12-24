package app.drawnway

import app.drawnway.core.Point

private const val FIELD = '\t'
private const val FIELDS = 8
private const val ID_AT = 0
private const val TIME_AT = 1
private const val ARRIVE_AT = 2
private const val DRIVE_AT = 3
private const val LAT_AT = 4
private const val LNG_AT = 5
private const val ROUTE_AT = 6
private const val TITLE_AT = 7
private const val MAX_TITLE = 80
private const val MAX_LAT = 90.0
private const val MAX_LNG = 180.0
private const val SECOND_MS = 1_000L

/** No drive takes longer than two days of driving, and none is planned as taking less than nothing. */
internal const val MAX_DRIVE_SECONDS = 48L * 60 * 60
internal const val MAX_PLANS = 50

/** How long before the time to leave the driver is told, as the system may bring the notice late. */
internal const val NOTICE_LEAD_MS = 10L * 60 * 1000

/** A plan is kept this long after its time to leave, then forgotten. */
private const val PAST_KEPT_MS = 24L * 60 * 60 * 1000

/** A drive the driver set a time for. */
data class PlannedDrive(
    val id: String,
    val title: String,
    /** When to be there, or when to leave. */
    val timeMillis: Long,
    val arrive: Boolean,
    /** How long the drive takes. Not used for a plan that says when to leave. */
    val driveSeconds: Long,
    /** The place headed for. Null for a saved route. */
    val point: Point? = null,
    val routeId: String? = null,
) {
    val leaveAtMillis: Long get() = if (arrive) timeMillis - driveSeconds * SECOND_MS else timeMillis

    val noticeAtMillis: Long get() = leaveAtMillis - NOTICE_LEAD_MS
}

/** The plans still worth keeping at [nowMillis], the one to leave for first at the top. */
internal fun currentPlans(
    plans: List<PlannedDrive>,
    nowMillis: Long,
): List<PlannedDrive> =
    plans
        .filter { it.leaveAtMillis >= nowMillis - PAST_KEPT_MS }
        .sortedBy { it.leaveAtMillis }
        .take(MAX_PLANS)

internal fun encodePlans(plans: List<PlannedDrive>): String =
    plans.joinToString("") { plan ->
        val title = plan.title.filterNot { it == FIELD || it == '\n' || it == '\r' }.take(MAX_TITLE)
        listOf(
            plan.id,
            plan.timeMillis,
            plan.arrive,
            plan.driveSeconds,
            plan.point?.lat ?: "",
            plan.point?.lng ?: "",
            plan.routeId.orEmpty(),
            title,
        ).joinToString(FIELD.toString()) + "\n"
    }

/** What [encodePlans] wrote. A damaged line is left out. */
internal fun decodePlans(text: String): List<PlannedDrive> =
    text
        .lineSequence()
        .take(MAX_PLANS)
        .mapNotNull(::planOf)
        .toList()

private fun planOf(line: String): PlannedDrive? {
    val fields = line.split(FIELD)
    if (fields.size != FIELDS || fields[ID_AT].isBlank()) return null
    val time = fields[TIME_AT].toLongOrNull()
    val drive = fields[DRIVE_AT].toLongOrNull()?.takeIf { it in 0..MAX_DRIVE_SECONDS }
    if (time == null || drive == null) return null
    val lat = fields[LAT_AT].toDoubleOrNull()?.takeIf { it in -MAX_LAT..MAX_LAT }
    val lng = fields[LNG_AT].toDoubleOrNull()?.takeIf { it in -MAX_LNG..MAX_LNG }
    return PlannedDrive(
        id = fields[ID_AT],
        title = fields[TITLE_AT].take(MAX_TITLE),
        timeMillis = time,
        arrive = fields[ARRIVE_AT] == "true",
        driveSeconds = drive,
        point = if (lat != null && lng != null) Point(lat, lng) else null,
        routeId = fields[ROUTE_AT].ifEmpty { null },
    )
}
