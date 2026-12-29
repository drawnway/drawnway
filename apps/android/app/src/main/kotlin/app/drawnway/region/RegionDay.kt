package app.drawnway.region

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Locale

/** The day the data of a region was made, as the language writes a date. */
internal fun regionDay(
    made: String,
    locale: Locale,
): String =
    try {
        LocalDate.parse(made).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    } catch (_: DateTimeParseException) {
        // The list comes from outside. A day it writes badly is shown as it came.
        made
    }
