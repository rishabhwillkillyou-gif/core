package com.maxrave.data.mediaservice

import com.maxrave.common.Config.SONG_CLICK
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.recommendation.RecordingIdentity
import com.maxrave.domain.utils.toTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import kotlin.test.*

/** Explicit -PradioOnline=true only: actual search/API/SQLite/handler/libmpv playback, no GUI. */
class RadioOnlineAcceptanceTest {
    @Test fun onlineSearchRadioRefreshMoodsReplenishAndManualQueue() = runBlocking<Unit> {
        check(java.lang.Boolean.getBoolean("rishify.radioOnline"))
        System.setProperty("rishify.radioTrace", "true")
        val session = RadioTestSession()
        val report = File(session.home, "online-acceptance.txt")
        fun record(message: String) { report.appendText(message+"\n"); println("RADIO_ONLINE $message") }
        fun unique(tracks: List<Track>) {
            assertEquals(tracks.size, tracks.map { it.videoId }.toSet().size)
            for (i in tracks.indices) for (j in 0 until i)
                assertFalse(RecordingIdentity.same(RecordingIdentity.key(tracks[i]), RecordingIdentity.key(tracks[j])), "duplicate ${tracks[i].title}")
        }
        try {
            session.settings.setEndlessQueue(true)
            for ((index, query) in listOf("Khudaya Ve", "Daft Punk Veridis Quo", "Arijit Singh Kesariya").withIndex()) {
                val found = withTimeout(45_000) { session.search.getSearchDataSong(query).last().data.orEmpty() }
                val seed = if (index == 0) found.first { it.title.equals("KHUDAYA VE", true) && it.artists.orEmpty().any { a -> a.name.contains("Salim", true) } }.toTrack()
                    else found.first().toTrack()
                record("SEED id=${seed.videoId} title=${seed.title} artists=${seed.artists}")
                val previousNative = session.nativePlayer()
                session.action {
                    session.handler.setQueueData(QueueData.Data(listTracks=listOf(seed), firstPlayedTrack=seed))
                    session.handler.loadMediaItem(seed, SONG_CLICK)
                }
                withTimeout(70_000) { session.handler.queueData.first { it.data.listTracks.size > 1 } }
                session.idle()
                withTimeout(60_000) {
                    while (session.nativePlayer() == null || session.nativePlayer() === previousNative ||
                        (session.nativePlayer()?.time ?: 0) < 1500) delay(100)
                }
                assertEquals(seed.videoId, session.handler.player.currentMediaItem?.mediaId)
                unique(session.handler.queueData.value.data.listTracks)
                record("PASS single-search-seed queue=${session.handler.queueData.value.data.listTracks.size} nativePosition=${session.nativePlayer()?.time}")
                val moods = if (index == 0) listOf("Similar","Chill","Energetic","Focus","Happy","Melancholy") else listOf("Similar","Chill")
                for (mood in moods) {
                    val native = checkNotNull(session.nativePlayer())
                    val before = native.time
                    assertTrue(session.handler.changeRadioMood(mood), "Mood failed: $query / $mood; ${session.handler.radioStatus.value}")
                    assertEquals(mood, session.handler.radioMood.value)
                    assertEquals(seed.videoId, session.handler.player.currentMediaItem?.mediaId)
                    assertSame(native, session.nativePlayer(), "Native playback handle changed")
                    assertTrue(native.time >= before-750, "Native playback position reset")
                    unique(session.handler.queueData.value.data.listTracks)
                    record("PASS mood=$mood queue=${session.handler.queueData.value.data.listTracks.size} nativeBefore=$before nativeAfter=${native.time} sameNativeHandle=true")
                }
                val oldIds = session.handler.queueData.value.data.listTracks.drop(1).map { it.videoId }.toSet()
                assertTrue(session.handler.refreshRadio(), "Refresh failed: ${session.handler.radioStatus.value}")
                assertTrue(session.handler.queueData.value.data.listTracks.drop(1).any { it.videoId !in oldIds })
                record("PASS fresh-refresh queue=${session.handler.queueData.value.data.listTracks.size}")
                // Move an upcoming song without restarting the current media handle.
                val queue = session.handler.queueData.value.data.listTracks
                val manual = queue.last()
                assertTrue(session.handler.moveQueuedTrackNext(queue.lastIndex, manual.videoId))
                assertEquals(manual.videoId, session.handler.queueData.value.data.listTracks[1].videoId)
                assertTrue(session.handler.refreshRadio())
                assertEquals(manual.videoId, session.handler.queueData.value.data.listTracks[1].videoId)
                record("PASS manual-play-next-and-preservation id=${manual.videoId}")
                // Real track transition near the end exercises the automatic low-water path.
                val count = session.handler.queueData.value.data.listTracks.size
                val target = session.handler.queueData.value.data.listTracks.last().videoId
                val precedingNative = session.nativePlayer()
                session.action { session.handler.player.seekTo(count-1, 0) }
                withTimeout(70_000) { session.handler.queueData.first { it.data.listTracks.size > count } }
                session.idle()
                withTimeout(60_000) {
                    while (true) {
                        val native = session.nativePlayer()
                        val position = native?.time ?: 0
                        delay(750)
                        if (native != null && native !== precedingNative && session.nativePlayer() === native &&
                            session.handler.player.currentMediaItem?.mediaId == target && session.handler.player.isPlaying &&
                            position >= 1000 && native.time > position+200) break
                    }
                }
                record("PASS automatic-replenishment before=$count after=${session.handler.queueData.value.data.listTracks.size} nativePosition=${session.nativePlayer()?.time}")
                val replay = session.handler.queueData.value.data.listTracks[session.handler.player.currentMediaItemIndex]
                session.handler.playNext(replay)
                assertEquals(replay.videoId, session.handler.queueData.value.data.listTracks[session.handler.player.currentMediaItemIndex+1].videoId)
                record("PASS intentional-replay id=${replay.videoId}")
            }
            record("PASS ALL ONLINE SCENARIOS profile=${session.home}")
            File("build/radio-online-profile.txt").apply { parentFile.mkdirs(); writeText(session.home.absolutePath) }
        } finally { session.close(); System.clearProperty("rishify.radioTrace") }
    }
}
