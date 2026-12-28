package app.drawnway

/** What the driver asked for by voice, as understood. Nothing is done yet. */
internal sealed interface VoiceCommand {
    /** The saved routes that go by the name said. Empty when none does. */
    data class UseRoute(
        val routes: List<SavedRoute>,
    ) : VoiceCommand

    data class AvoidStreet(
        val name: String,
    ) : VoiceCommand

    data class Plain(
        val action: SpokenAction,
    ) : VoiceCommand
}

/** A word heard, as it is compared, and where it is in the text. A Chinese character is a word. */
internal data class SpokenWord(
    val key: String,
    val start: Int,
    val end: Int,
)

internal fun spokenWords(text: String): List<SpokenWord> =
    buildList {
        var start = 0
        while (start < text.length) {
            val end = wordEnd(text, start)
            if (end > start) add(SpokenWord(searchKey(text.substring(start, end)), start, end))
            start = maxOf(end, start + 1)
        }
    }

/** Where the word that begins at [start] ends, which is [start] when none does. */
private fun wordEnd(
    text: String,
    start: Int,
): Int {
    if (Character.isIdeographic(text[start].code)) return start + 1
    var end = start
    while (end < text.length && text[end].isPartOfWord()) end++
    return end
}

private fun Char.isPartOfWord() = (isLetterOrDigit() || category == CharCategory.NON_SPACING_MARK) && !Character.isIdeographic(code)

/** The command in [text], or null when it is none of the [grammar]. */
internal fun heardCommand(
    text: String,
    grammar: VoiceGrammar,
    saved: List<SavedRoute>,
): VoiceCommand? {
    val said = spokenWords(text).without(grammar.courtesy)
    val keys = said.map { it.key }
    val action =
        grammar.actions[keys] ?: grammar.find.firstNotNullOfOrNull { keys.after(it)?.let(grammar.actions::get) }?.takeIf { it.canBeFound() }
    if (action != null) return VoiceCommand.Plain(action)
    val rest = { openings: List<List<String>> ->
        openings.firstOrNull { keys.after(it) != null }?.let { text.substring(said[it.size].start, said.last().end) }
    }
    return rest(grammar.avoid)?.let(VoiceCommand::AvoidStreet) ?: rest(grammar.use)?.let { VoiceCommand.UseRoute(saved.called(it)) }
}

/** What follows [opening], or null when it is not how this begins or nothing follows. */
private fun List<String>.after(opening: List<String>): List<String>? =
    if (size > opening.size && subList(0, opening.size) == opening) drop(opening.size) else null

private fun SpokenAction.canBeFound(): Boolean =
    when (this) {
        SpokenAction.Fuel, SpokenAction.Parking, SpokenAction.Charging, SpokenAction.Food -> true
        SpokenAction.Menu, SpokenAction.AvoidedPlaces, SpokenAction.Search -> true
        else -> false
    }

private fun List<SpokenWord>.without(courtesy: List<List<String>>): List<SpokenWord> {
    var left = this
    // More than one can be said: the name of the app, then a please.
    do {
        val before = left.size
        for (polite in courtesy) {
            val keys = left.map { it.key }
            if (keys.size <= polite.size) continue
            if (keys.take(polite.size) == polite) {
                left = left.drop(polite.size)
            } else if (keys.takeLast(polite.size) == polite) {
                left = left.dropLast(polite.size)
            }
        }
    } while (left.size < before)
    return left
}

/** The routes by the [name] said: the ones named just so, or else the ones that hold it, or else the ones close to it. */
internal fun List<SavedRoute>.called(name: String): List<SavedRoute> {
    val wanted = nameKey(name)
    if (wanted.isEmpty()) return emptyList()
    val named = mapNotNull { route -> route.title?.let { route to nameKey(it) } }
    return named
        .filter { (_, key) -> key == wanted }
        .ifEmpty { named.filter { (_, key) -> wanted in key } }
        .ifEmpty { named.filter { (_, key) -> isCloseTo(wanted, key) } }
        .map { (route, _) -> route }
}

private fun nameKey(name: String) = spokenWords(name).joinToString(" ") { it.key }
