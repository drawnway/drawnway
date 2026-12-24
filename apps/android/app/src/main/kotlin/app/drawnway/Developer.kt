package app.drawnway

private const val KEY_DEVELOPER = "developer"
private const val KEY_MATCHER = "developer_matcher"
private const val KEY_RECORDS = "developer_records"

/** What is shown and kept for whoever looks for a fault in the app. All of it is off until turned on. */
data class Developer(
    val on: Boolean = false,
    /** What the app makes of each position is written on the panel during a trip. */
    val matcher: Boolean = false,
    /** The positions of each trip are recorded on the phone, for a bug report. */
    val records: Boolean = false,
) {
    val showsMatcher: Boolean get() = on && matcher
    val recordsDrives: Boolean get() = on && records

    fun toValues(): Map<String, String> =
        mapOf(KEY_DEVELOPER to on.toString(), KEY_MATCHER to matcher.toString(), KEY_RECORDS to records.toString())

    companion object {
        val KEYS: List<String> = listOf(KEY_DEVELOPER, KEY_MATCHER, KEY_RECORDS)

        fun of(
            values: Map<String, String>,
            kept: Developer,
        ): Developer =
            Developer(
                on = values[KEY_DEVELOPER]?.toBooleanStrictOrNull() ?: kept.on,
                matcher = values[KEY_MATCHER]?.toBooleanStrictOrNull() ?: kept.matcher,
                records = values[KEY_RECORDS]?.toBooleanStrictOrNull() ?: kept.records,
            )
    }
}
