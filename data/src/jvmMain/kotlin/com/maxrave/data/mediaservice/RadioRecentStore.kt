package com.maxrave.data.mediaservice

import com.maxrave.data.io.getHomeFolderPath
import com.maxrave.domain.data.model.browse.album.Track
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Separate additive file; never changes the music DB or existing preferences format. IO only. */
internal class RadioRecentStore(
    private val file: File = File(getHomeFolderPath(listOf(".rishify")), "radio-recent-v2.json"),
) {
    @Serializable private data class Entry(val track: Track, val playedAt: Long)
    private val json = Json { ignoreUnknownKeys = true }
    private var entries: List<Entry>? = null

    @Synchronized fun recent(): List<Track> {
        if (entries == null) {
            entries = runCatching {
                if (file.exists()) json.decodeFromString<List<Entry>>(file.readText()) else emptyList()
            }.getOrElse { emptyList() }
        }
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        entries = entries.orEmpty().filter { it.playedAt >= cutoff }.take(1000)
        return entries.orEmpty().map { it.track }
    }

    @Synchronized fun record(track: Track) {
        recent()
        entries = (listOf(Entry(track, System.currentTimeMillis())) + entries.orEmpty().filterNot { it.track.videoId == track.videoId }).take(1000)
        file.parentFile.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(entries.orEmpty()))
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
