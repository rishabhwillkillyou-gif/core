package com.maxrave.data.mediaservice

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.recommendation.*
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.withTimeoutOrNull

/** The desktop repository-to-queue candidate pipeline. All discovery shares one finite budget. */
internal class RadioDiscovery(
    private val songs: SongRepository,
    private val search: SearchRepository,
    private val guard: RadioDuplicateGuard,
    private val trace: (String, String) -> Unit = RadioDiagnostics::record,
) {
    data class Result(val tracks: List<Track>, val requests: Int, val errors: Int, val exhausted: Boolean)
    private data class Request(val kind: String, val seed: Track, val query: String? = null, val token: String? = null, val page: Int = 0)

    suspend fun discover(seed: Track, queued: List<Track>, mood: String,
        taste: PersonalRadioRanker.TasteSnapshot, allowExplicit: Boolean,
        limit: Int = 15, maxRequests: Int = 8, budgetMs: Long = 45_000): Result {
        val pending = ArrayDeque<Request>()
        val visited = mutableSetOf<String>()
        val chosen = mutableListOf<Track>()
        var requests = 0; var errors = 0
        val deadline = System.nanoTime() + budgetMs * 1_000_000
        fun related(track: Track) { pending.addLast(Request("related", track)) }
        fun artists(track: Track) {
            track.artists.orEmpty().map { it.name }.filter { it.isNotBlank() }.distinct().take(2).forEach {
                pending.addLast(Request("search", track, "$it ${if (mood == "Similar") "songs" else mood.lowercase()+" music"}"))
            }
        }
        if (mood == "Similar") { related(seed); artists(seed) }
        else { artists(seed); related(seed) }
        trace("discovery.start", "seed=${seed.videoId} title=${seed.title} artists=${seed.artists} mood=$mood queued=${queued.size} budget=$maxRequests/$budgetMs")
        while (pending.isNotEmpty() && requests < maxRequests && chosen.size < limit) {
            val remaining = (deadline-System.nanoTime())/1_000_000
            if (remaining <= 0) break
            val request = pending.removeFirst()
            val key = if (request.kind == "search") "search:${request.query?.lowercase()}"
                else "${request.kind}:${request.seed.videoId}:${request.token}"
            if (!visited.add(key)) continue
            requests++
            trace("provider.request", "attempt=$requests kind=${request.kind} seed=${request.seed.videoId} mood=$mood query=${request.query} continuation=${request.token}")
            var continuation: String? = null
            val batch = try {
                withTimeoutOrNull(minOf(10_000, remaining)) {
                    when (request.kind) {
                        "search" -> {
                            val response = search.getSearchDataSong(checkNotNull(request.query)).lastOrNull()
                            trace("provider.search", "query=${request.query} response=$response data=${response?.data}")
                            if (response !is Resource.Success) { errors++; trace("provider.error", "${response?.message}") }
                            response?.data.orEmpty().map { it.toTrack() }
                        }
                        "continuation" -> {
                            val response = songs.getContinueTrack("RDAMVM${request.seed.videoId}", checkNotNull(request.token), false).lastOrNull()
                            continuation = response?.second
                            if (response?.first == null) { errors++; trace("provider.error", "continuation failed or returned no response") }
                            response?.first.orEmpty()
                        }
                        else -> {
                            val response = songs.getRelatedData(request.seed.videoId).lastOrNull()
                            trace("provider.related", "seed=${request.seed.videoId} response=$response data=${response?.data}")
                            if (response !is Resource.Success) { errors++; trace("provider.error", "${response?.message}") }
                            continuation = response?.data?.second
                            response?.data?.first.orEmpty()
                        }
                    }
                } ?: run { errors++; trace("provider.timeout", key); emptyList() }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { errors++; trace("provider.error", "$key ${error.stackTraceToString()}"); emptyList() }
            // Related data broadens the artist neighbourhood for mood search; it must not
            // inject unqualified Similar results into a different selected mood.
            val eligible = batch.filter { allowExplicit || !it.isExplicit }
            val filtered = guard.inspect(eligible, queued + chosen, 100)
            val moodEligible = if (mood != "Similar" && request.kind != "search") emptyList() else filtered.tracks
            val ranked = PersonalRadioRanker().rank(seed, moodEligible.mapIndexed { index, track ->
                PersonalRadioRanker.Candidate(track, (1.0-index.toDouble()/moodEligible.size.coerceAtLeast(1)).coerceAtLeast(0.35), index)
            }, taste, limit-chosen.size).map { it.track }
            chosen += ranked
            trace("filter.batch", "attempt=$requests raw=${batch.size} mapperAvailabilityFalse=${batch.count { !it.isAvailable }} explicitEligible=${eligible.size} unique=${filtered.tracks.size} exactId=${filtered.exactIds} normalizedRecording=${filtered.recordings} persistentHistory=${filtered.persistentHistory} blankId=${filtered.blankIds} moodEligible=${moodEligible.size} ranked=${ranked.size} chosen=${chosen.size} continuation=$continuation")
            if (mood == "Similar" && continuation != null && request.page < 2) {
                pending.addFirst(Request("continuation", request.seed, token=continuation, page=request.page+1))
            }
            // Even excluded recordings remain valid discovery seeds. This prevents a history-
            // saturated first batch from starving its related artist/track neighbourhood.
            batch.filter { it.videoId.isNotBlank() }.distinctBy { it.artists?.firstOrNull()?.name }.take(3).forEach {
                if (mood == "Similar") related(it)
                artists(it)
            }
            if (pending.size > 30) while (pending.size > 30) pending.removeLast()
        }
        trace("discovery.end", "requests=$requests errors=$errors selected=${chosen.size} budgetExhausted=${requests >= maxRequests}")
        return Result(chosen, requests, errors, chosen.size < limit)
    }
}
