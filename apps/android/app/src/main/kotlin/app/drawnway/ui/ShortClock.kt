package app.drawnway.ui

/** This pattern of the clock with no word for the half of the day, such as AM. */
internal fun String.withoutDayHalf(): String = filterNot { it in DAY_HALF }.trim { it.isWhitespace() || Character.isSpaceChar(it) }

private const val DAY_HALF = "abB"
