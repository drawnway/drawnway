package app.drawnway.voice

import java.io.File

private const val SAMPLE_CLIPS = 3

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
     * sentence never has two voices.
     */
    fun filesFor(ids: List<String>): List<File>? = ids.mapNotNull(clips::get).takeIf { ids.isNotEmpty() && it.size == ids.size }

    /** What to play to try the voice: the first of [sentences] it can say whole, or a few of its clips. */
    fun sampleFiles(sentences: List<List<String>>): List<File> =
        sentences.firstNotNullOfOrNull(::filesFor) ?: clips.entries
            .sortedBy { it.key }
            .take(SAMPLE_CLIPS)
            .map { it.value }
}
