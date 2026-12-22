package app.drawnway.voice

private const val UNICODE_DIGITS = 4
private const val HEX = 16

/** A value of the manifest. Only texts are used; the rest is kept as written, to be checked. */
internal sealed interface JsonValue {
    data class Text(
        val value: String,
    ) : JsonValue

    data class Other(
        val literal: String,
    ) : JsonValue
}

private val LITERAL = Regex("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?|true|false|null")

/**
 * Reads one JSON object whose values are not objects or lists, which is all a manifest holds.
 * It does not recurse, so no input makes it run out of stack. Android's own JSON classes are
 * not used because they cannot be run in the tests of this app.
 *
 * Throws [IllegalArgumentException] for anything else.
 */
internal class FlatJson(
    private val text: String,
) {
    private var at = 0

    fun read(): Map<String, JsonValue> {
        val values = HashMap<String, JsonValue>()
        expect('{')
        if (!taken('}')) {
            do {
                val key = string()
                expect(':')
                require(values.put(key, value()) == null) { "a key twice" }
            } while (taken(','))
            expect('}')
        }
        skipSpace()
        require(at == text.length) { "text after the object" }
        return values
    }

    private fun value(): JsonValue {
        skipSpace()
        if (text.getOrNull(at) == '"') return JsonValue.Text(string())
        val literal = LITERAL.matchAt(text, at)?.value
        requireNotNull(literal) { "not a value" }
        at += literal.length
        return JsonValue.Other(literal)
    }

    private fun string(): String {
        expect('"')
        return buildString {
            var char = next()
            while (char != '"') {
                append(if (char == '\\') escaped() else char)
                char = next()
            }
        }
    }

    private fun escaped(): Char =
        when (val char = next()) {
            '"', '\\', '/' -> char
            'b', 'f', 'n', 'r', 't' -> ' '
            'u' -> unicode()
            else -> throw IllegalArgumentException("unknown escape")
        }

    private fun unicode(): Char {
        require(at + UNICODE_DIGITS <= text.length) { "a short escape" }
        val code = text.substring(at, at + UNICODE_DIGITS).toInt(HEX)
        at += UNICODE_DIGITS
        return code.toChar()
    }

    private fun next(): Char {
        require(at < text.length) { "cut short" }
        return text[at++]
    }

    private fun skipSpace() {
        while (at < text.length && text[at].isWhitespace()) at++
    }

    private fun taken(char: Char): Boolean {
        skipSpace()
        val found = text.getOrNull(at) == char
        if (found) at++
        return found
    }

    private fun expect(char: Char) = require(taken(char)) { "expected $char" }
}
