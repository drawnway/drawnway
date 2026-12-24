package app.drawnway

/** Shorter than this, a word with a letter changed is most often another word. */
private const val ONE_SLIP_LETTERS = 4
private const val TWO_SLIPS_LETTERS = 8
private val BETWEEN_WORDS = Regex("[^\\p{L}\\p{N}]+")

/**
 * Whether each word of [wanted] is, but for a slip or two, how a word of [name] begins. Both in
 * plain text. A letter left out, added, changed or swapped with the next is one slip.
 */
internal fun isCloseTo(
    wanted: String,
    name: String,
): Boolean {
    val typed = wanted.split(BETWEEN_WORDS).filter { it.isNotEmpty() }
    val words = name.split(BETWEEN_WORDS).filter { it.isNotEmpty() }
    return typed.isNotEmpty() && typed.all { word -> words.any { slips(word, it) <= allowed(word) } }
}

private fun allowed(word: String): Int =
    when {
        word.length >= TWO_SLIPS_LETTERS -> 2
        word.length >= ONE_SLIP_LETTERS -> 1
        else -> 0
    }

/** The fewest slips between [typed] and any beginning of [word]: the driver may still be typing. */
private fun slips(
    typed: String,
    word: String,
): Int {
    var before = IntArray(word.length + 1)
    var last = IntArray(word.length + 1) { it }
    for (i in 1..typed.length) {
        val row = IntArray(word.length + 1)
        row[0] = i
        for (j in 1..word.length) {
            val changed = last[j - 1] + if (typed[i - 1] == word[j - 1]) 0 else 1
            row[j] = minOf(changed, last[j] + 1, row[j - 1] + 1)
            val swapped = i > 1 && j > 1 && typed[i - 1] == word[j - 2] && typed[i - 2] == word[j - 1]
            if (swapped) row[j] = minOf(row[j], before[j - 2] + 1)
        }
        before = last
        last = row
    }
    return last.min()
}
