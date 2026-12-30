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

    private val answers = LinkedHashMap<String, Answer>()

    /** One for each question being asked: a slow service holds up nobody who asks another. */
    private val asking = HashMap<String, Mutex>()

    /** The answer to [question], asked for with [ask] when it is not kept. */
    suspend fun of(
        question: String,
        ask: suspend () -> ByteArray?,
    ): ByteArray? =
        kept(question) ?: gateOf(question).withLock {
            kept(question) ?: ask()?.also { keep(question, it) }
        }

    /** An answer that cannot be read is no answer: it is asked for anew. */
    fun forget(question: String) {
        synchronized(answers) { answers.remove(question) }
    }

    private fun kept(question: String): ByteArray? =
        synchronized(answers) {
            val now = nowMs()
            // A clock set back makes an answer look like one of the future, which is not trusted.
            answers.values.removeAll { now - it.atMs !in 0 until KEEP_MS }
            answers[question]?.bytes
        }

    private fun keep(
        question: String,
        bytes: ByteArray,
    ) = synchronized(answers) {
        if (answers.size >= MOST_KEPT) answers.remove(answers.keys.first())
        answers[question] = Answer(bytes, nowMs())
    }

    private fun gateOf(question: String): Mutex =
        synchronized(answers) {
            if (asking.size >= MOST_KEPT) asking.values.removeAll { !it.isLocked }
            asking.getOrPut(question, ::Mutex)
        }
}
