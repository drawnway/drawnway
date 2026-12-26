package app.drawnway

/** [name], or [name] with the first free number after it when a route in [taken] has it. */
internal fun uniqueName(
    name: String?,
    taken: Collection<String>,
): String? {
    if (name == null) return null
    // The rule rename uses: lowercasing both sides would tell apart names it calls equal.
    val free = { candidate: String -> taken.none { it.equals(candidate, ignoreCase = true) } }
    if (free(name)) return name
    // The number fits inside the limit, or renaming to the same name would cut it off.
    return generateSequence(2) { it + 1 }
        .map { " ($it)" }
        .map { number -> numbered(name, number) }
        .first(free)
}

internal fun numbered(
    name: String,
    number: String,
): String = wholeText(name, MAX_NAME_CHARS - number.length).trimEnd() + number
