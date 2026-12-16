package dev.katsumi.data.anilist

import kotlinx.coroutines.delay

/**
 * Client-side sliding-window throttle: at most [limit] acquisitions within any
 * [windowMs] window. AniList's documented ceiling is 90 requests per minute.
 */
class Throttle(
    private val limit: Int = DEFAULT_LIMIT,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val stamps = ArrayDeque<Long>()

    /** Waits until a request slot is free, then records it. */
    suspend fun acquire() {
        while (true) {
            val now = clock()
            while (stamps.isNotEmpty() && now - stamps.first() >= windowMs) {
                stamps.removeFirst()
            }
            if (stamps.size < limit) {
                stamps.addLast(now)
                return
            }
            val wait = stamps.first() + windowMs - now
            sleeper(if (wait > 0) wait else 1L)
        }
    }

    companion object {
        const val DEFAULT_LIMIT = 90
        const val DEFAULT_WINDOW_MS = 60_000L
    }
}
