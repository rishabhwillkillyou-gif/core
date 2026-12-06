package com.maxrave.domain.recommendation

import com.maxrave.domain.data.model.browse.album.Track
import kotlin.math.abs

/** Conservative recording comparison. Performance/version qualifiers are never discarded. */
object RecordingIdentity {
    data class Key(val id: String, val title: String, val artist: String, val seconds: Int?)

    fun key(track: Track): Key {
        val artist = normalize(track.artists?.firstOrNull()?.name.orEmpty())
            .removeSuffix(" topic").removeSuffix(" vevo").trim()
        var title = normalize(track.title)
        if (artist.isNotEmpty() && title.startsWith("$artist ")) title = title.removePrefix("$artist ")
        title = title.replace(packaging, " ").replace(spaces, " ").trim()
        // Album metadata can identify a live/acoustic version even when its track title does not.
        val albumVersion = versionWords.findAll(normalize(track.album?.name.orEmpty())).map { it.value }.distinct().sorted().toList()
        if (albumVersion.isNotEmpty()) title += " album-version " + albumVersion.joinToString(" ")
        return Key(track.videoId, title, artist, track.durationSeconds?.takeIf { it > 0 })
    }

    fun same(a: Key, b: Key): Boolean {
        if (a.id.isNotBlank() && a.id == b.id) return true
        // Missing/ambiguous artists must not collapse unrelated songs with common names.
        if (a.title.isBlank() || a.artist.isBlank() || a.title != b.title || a.artist != b.artist) return false
        // Large duration differences can indicate another performance or extended recording.
        return a.seconds == null || b.seconds == null || abs(a.seconds - b.seconds) <= 8
    }

    private fun normalize(value: String) = value.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").replace(spaces, " ").trim()
    private val spaces = Regex("\\s+")
    private val versionWords = Regex("\\b(live|acoustic|instrumental|remix|cover|demo|slowed|nightcore)\\b")
    private val packaging = Regex("\\b(official(?: music)?(?: video| audio)?|music video|lyrics?|lyrical|visuali[sz]er|hd|hq|4k|1080p)\\b")
}

/** Session history is independent of queue trimming, mood changes and refreshes. */
class RadioDuplicateGuard {
    private val playedIds = mutableSetOf<String>()
    private val recordings = mutableMapOf<Pair<String, String>, MutableList<RecordingIdentity.Key>>()

    fun remember(track: Track) {
        val key = RecordingIdentity.key(track)
        if (!playedIds.add(key.id)) return
        recordings.getOrPut(key.title to key.artist) { mutableListOf() }.add(key)
    }

    fun filter(candidates: List<Track>, queued: List<Track>, limit: Int): List<Track> {
        val ids = playedIds.toMutableSet()
        val keys = recordings.mapValues { it.value.toMutableList() }.toMutableMap()
        fun add(track: Track) {
            val key = RecordingIdentity.key(track)
            ids.add(key.id)
            keys.getOrPut(key.title to key.artist) { mutableListOf() }.add(key)
        }
        queued.forEach(::add)
        val out = ArrayList<Track>()
        for (track in candidates) {
            if (out.size >= limit) break
            val key = RecordingIdentity.key(track)
            if (!track.isAvailable || key.id.isBlank() || key.id in ids ||
                keys[key.title to key.artist].orEmpty().any { RecordingIdentity.same(it, key) }) continue
            out.add(track)
            add(track)
        }
        return out
    }
}
