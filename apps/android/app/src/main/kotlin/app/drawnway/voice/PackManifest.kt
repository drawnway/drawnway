package app.drawnway.voice

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

internal const val MANIFEST_NAME = "voice.json"
internal const val MANIFEST_BYTES = 8 * 1024
internal const val PACK_FORMAT = 1
internal const val PACK_TEXT_CHARS = 60
internal const val PACK_URL_CHARS = 200
private const val LANGUAGE_CHARS = 35

/**
 * What a voice pack says of itself. Every value comes from whoever made the pack: it is shown
 * as plain text and nothing in it is opened or run.
 */
data class PackManifest(
    val name: String,
    /** A BCP 47 tag, such as `pt-BR`. */
    val language: String,
    val author: String,
    val license: String,
    val url: String? = null,
)

/** Reads `voice.json`. Null when it is not a manifest of a format known here. */
internal fun readManifest(bytes: ByteArray): PackManifest? {
    if (bytes.size > MANIFEST_BYTES) return null
    return try {
        val text =
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        manifestOf(FlatJson(text.removePrefix("\uFEFF")).read())
    } catch (_: CharacterCodingException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun manifestOf(values: Map<String, JsonValue>): PackManifest? {
    if (values["format"] != JsonValue.Other(PACK_FORMAT.toString())) return null
    val name = values.text("name", PACK_TEXT_CHARS)
    val language = values.text("language", LANGUAGE_CHARS)
    val author = values.text("author", PACK_TEXT_CHARS)
    val license = values.text("license", PACK_TEXT_CHARS)
    val url = values.text("url", PACK_URL_CHARS)
    val complete = name != null && language != null && author != null && license != null
    return if (complete) PackManifest(name, language, author, license, url) else null
}

/** A text worth showing: none of the invisible characters that reorder or hide what follows. */
internal fun packText(
    value: String,
    limit: Int,
): String? {
    // By code point, as the core counts: what one phone writes the other must read.
    val shown =
        buildString {
            value.codePoints().forEach { point ->
                if (!Character.isISOControl(point) && Character.getType(point) != Character.FORMAT.toInt()) appendCodePoint(point)
            }
        }.trim()
    return shown.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= limit }
}

private fun Map<String, JsonValue>.text(
    key: String,
    limit: Int,
): String? = (this[key] as? JsonValue.Text)?.let { packText(it.value, limit) }

internal fun PackManifest.toJson(): String {
    val fields =
        listOfNotNull(
            "name" to name,
            "language" to language,
            "author" to author,
            "license" to license,
            url?.let { "url" to it },
        )
    val body = fields.joinToString(",") { (key, value) -> "\"$key\":${quoted(value)}" }
    return "{\"format\":$PACK_FORMAT,$body}"
}

private fun quoted(value: String): String =
    buildString {
        append('"')
        for (char in value) {
            if (char == '"' || char == '\\') append('\\')
            if (!char.isISOControl()) append(char)
        }
        append('"')
    }
