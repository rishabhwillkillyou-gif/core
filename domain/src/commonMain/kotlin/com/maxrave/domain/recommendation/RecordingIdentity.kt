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
    private val persistentIds = mutableSetOf<String>()
    private val recordings = mutableMapOf<Pair<String, String>, MutableList<RecordingIdentity.Key>>()

    fun remember(track: Track) = remember(track, false)

    fun remember(track: Track, persistent: Boolean) {
        val key = RecordingIdentity.key(track)
        if (persistent) persistentIds.add(key.id)
        if (!playedIds.add(key.id)) return
        recordings.getOrPut(key.title to key.artist) { mutableListOf() }.add(key)
    }

    fun filter(candidates: List<Track>, queued: List<Track>, limit: Int): List<Track> {
        return inspect(candidates, queued, limit).tracks
    }

    data class Filtering(val tracks: List<Track>, val exactIds: Int, val recordings: Int,
        val persistentHistory: Int, val blankIds: Int, val overLimit: Int)

    fun inspect(candidates: List<Track>, queued: List<Track>, limit: Int): Filtering {
        val ids = playedIds.toMutableSet()
        val keys = recordings.mapValues { it.value.toMutableList() }.toMutableMap()
        fun add(track: Track) {
            val key = RecordingIdentity.key(track)
            ids.add(key.id)
            keys.getOrPut(key.title to key.artist) { mutableListOf() }.add(key)
        }
        queued.forEach(::add)
        val out = ArrayList<Track>()
        var exact = 0; var recording = 0; var persistent = 0; var blank = 0; var overLimit = 0
        for (track in candidates) {
            val key = RecordingIdentity.key(track)
            if (key.id.isBlank()) { blank++; continue }
            if (key.id in ids) {
                exact++; if (key.id in persistentIds) persistent++
                continue
            }
            val matches = keys[key.title to key.artist].orEmpty().filter { RecordingIdentity.same(it, key) }
            if (matches.isNotEmpty()) {
                recording++; if (matches.any { it.id in persistentIds }) persistent++
                continue
            }
            // isAvailable is a mapper placeholder (SongItem.toTrack sets false), not
            // provider playability. Actual playback errors are handled by the player.
            if (out.size >= limit) { overLimit++; continue }
            out.add(track)
            add(track)
        }
        return Filtering(out, exact, recording, persistent, blank, overLimit)
    }
}
