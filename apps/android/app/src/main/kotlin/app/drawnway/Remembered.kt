package app.drawnway

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An answer of the weather is as good as new for this long. */
private const val KEEP_MS = 10 * 60_000L

/** Answers of the weather agencies are large, and few are of use at the same time. */
private const val MOST_KEPT = 16

/** Answers kept for a while, so that all who need the same one at about the same time ask for it once. */
internal class Remembered(
    private val nowMs: () -> Long,
) {
    private class Answer(
        val bytes: ByteArray,
        val atMs: Long,
    )

    private val gate = Mutex()
    private val answers = LinkedHashMap<String, Answer>()

    /** The answer to [question], asked for with [ask] when it is not kept. One question at a time: the next may be the same. */
    suspend fun of(
        question: String,
        ask: suspend () -> ByteArray?,
    ): ByteArray? =
        gate.withLock {
            val now = nowMs()
            // A clock set back makes an answer look like one of the future, which is not trusted.
            answers.values.removeAll { now - it.atMs !in 0 until KEEP_MS }
            answers[question]?.bytes ?: ask()?.also {
                if (answers.size >= MOST_KEPT) answers.remove(answers.keys.first())
                answers[question] = Answer(it, nowMs())
            }
        }
}
