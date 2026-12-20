package app.drawnway.ui

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Keeps the last [maxEntries] results of an expensive [render] and computes a missing one on
 * [dispatcher], so no caller draws on the main thread. Two callers that miss on the same key
 * at once both render it, which costs a little time and nothing else.
 */
internal class RenderCache<K : Any, V : Any>(
    private val maxEntries: Int,
    private val dispatcher: CoroutineDispatcher,
    private val render: (K) -> V,
) {
    private val lock = Any()

    // Access order, so the entry unused for longest is the one dropped.
    private val entries =
        object : LinkedHashMap<K, V>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > maxEntries
        }

    /** The cached result, or null when [get] has not produced it yet. */
    fun peek(key: K): V? = synchronized(lock) { entries[key] }

    suspend fun get(key: K): V {
        peek(key)?.let { return it }
        val rendered = withContext(dispatcher) { render(key) }
        synchronized(lock) { entries[key] = rendered }
        return rendered
    }

    private companion object {
        const val INITIAL_CAPACITY = 16
        const val LOAD_FACTOR = 0.75f
    }
}
