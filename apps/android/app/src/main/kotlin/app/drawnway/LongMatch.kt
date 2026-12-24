package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.joinedAnswers
import app.drawnway.nav.RoadAnswer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "LongMatch"

/**
 * Matches a line to the roads, a long one in several requests whose answers are made one. One
 * request with no answer is no answer about the line, since part of it would pass for checked.
 */
internal fun matchInPieces(
    match: suspend (String) -> RoadAnswer,
    join: suspend (List<ByteArray>) -> ByteArray?,
): suspend (List<String>) -> RoadAnswer =
    pieces@{ requests ->
        val answers = mutableListOf<ByteArray>()
        for (request in requests) {
            val answer = match(request)
            answers += answer.bytes ?: return@pieces answer
        }
        RoadAnswer(answers.singleOrNull() ?: join(answers))
    }

internal fun nativeJoin(compute: CoroutineDispatcher): suspend (List<ByteArray>) -> ByteArray? =
    { answers ->
        withContext(compute) {
            try {
                joinedAnswers(answers)
            } catch (e: CoreException) {
                Log.w(TAG, "The answers about a long route do not fit together (${e.javaClass.simpleName})")
                null
            }
        }
    }
