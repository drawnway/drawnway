package app.drawnway.voice

import java.io.File

private const val SAMPLE_CLIPS = 3

/** Says "then" between two instructions. Packs from before it was asked for have none. */
private const val THEN_CLIP = "announce-then-between"

/**
 * What a recorded voice has of a sentence. Not [whole]: only the first of its two instructions,
 * to be heard when no speech engine can say them both.
 */
data class Recorded(
    val files: List<File>,
    val whole: Boolean = true,
)

/** A recorded voice kept on the device. */
class VoicePack(
    val id: String,
    val manifest: PackManifest,
    private val clips: Map<String, File>,
) {
    val clipCount: Int get() = clips.size

    internal val files: Collection<File> get() = clips.values

    /**
     * The files that say a sentence made of [ids]. Null when it cannot be built from clips or
     * one of them is missing: the whole sentence is then said by the speech engine, so one
     * sentence never has two voices. Two instructions are clear without the word between them, so
     * that one may be missing: with no speech engine the driver would else hear neither.
     */
    fun filesFor(ids: List<String>): List<File>? = whole(ids) ?: if (THEN_CLIP in ids) whole(ids - THEN_CLIP) else null

    /** What to say a sentence made of [ids] with. Null when not even its first instruction is here. */
    internal fun recordedFor(ids: List<String>): Recorded? =
        filesFor(ids)?.let { Recorded(it) }
            ?: if (THEN_CLIP in ids) whole(ids.takeWhile { it != THEN_CLIP })?.let { Recorded(it, whole = false) } else null

    private fun whole(ids: List<String>): List<File>? = ids.mapNotNull(clips::get).takeIf { ids.isNotEmpty() && it.size == ids.size }

    /** What to play to try the voice: the first of [sentences] it can say whole, or a few of its clips. */
    fun sampleFiles(sentences: List<List<String>>): List<File> =
        sentences.firstNotNullOfOrNull(::filesFor) ?: clips.entries
            .sortedBy { it.key }
            .take(SAMPLE_CLIPS)
            .map { it.value }
}
