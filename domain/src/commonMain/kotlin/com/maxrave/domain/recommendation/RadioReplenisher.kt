package com.maxrave.domain.recommendation

import com.maxrave.domain.data.model.browse.album.Track

/** Bounded breadth-first exploration of provider-related songs; never falls back to duplicates. */
class RadioReplenisher(private val guard: RadioDuplicateGuard) {
    data class Result(val tracks: List<Track>, val requests: Int, val exhausted: Boolean)

    suspend fun replenish(
        seed: Track,
        queued: List<Track>,
        limit: Int = 15,
        maxRequests: Int = 4,
        fetch: suspend (Track) -> List<Track>,
    ): Result {
        val pending = ArrayDeque<Track>().apply { add(seed) }
        val visited = mutableSetOf<String>()
        val chosen = mutableListOf<Track>()
        var requests = 0
        while (pending.isNotEmpty() && requests < maxRequests && chosen.size < limit) {
            val next = pending.removeFirst()
            if (!visited.add(next.videoId)) continue
            requests++
            val batch = fetch(next)
            chosen += guard.filter(batch, queued + chosen, limit - chosen.size)
            // Stay on the same provider neighbourhood. Distinct artists get exploration priority.
            batch.distinctBy { it.artists?.firstOrNull()?.name }.take(6).forEach {
                if (it.videoId !in visited) pending.addLast(it)
            }
        }
        return Result(chosen, requests, chosen.size < limit)
    }
}
