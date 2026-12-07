package com.maxrave.data.mediaservice

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.mediaservice.handler.QueueData
import kotlin.test.*

class RadioQueueStateTest {
    private fun song(id: String) = Track(null, listOf(Artist("artist", "Artist")), null, 200, true, false, null, null, "Song $id", id, null, null, null, null)
    private fun seed() = QueueData(data = QueueData.Data(listTracks = listOf(song("seed"))))

    @Test fun playableSearchSeedBecomesReadyBeforeFirstRecommendations() {
        val created = seed()
        val ready = created.initializeRadioSeed("seed", "seed")
        assertEquals(QueueData.StateSource.STATE_INITIALIZED, ready.queueState)
        assertSame(created.data, ready.data)
        // No recommendation batch is needed to enable a retry after a provider failure.
        assertSame(ready, ready.initializeRadioSeed("seed", "seed"))
    }

    @Test fun staleOrUnloadedSeedCannotInitializeQueue() {
        val created = seed()
        assertSame(created, created.initializeRadioSeed("old", "seed"))
        assertSame(created, created.initializeRadioSeed("seed", "old"))
        assertSame(created, created.initializeRadioSeed("seed", null))
    }

    @Test fun initialSeedDoesNotOverridePlaylistLoadingOrAnEmptyQueue() {
        for (state in listOf(QueueData.StateSource.STATE_INITIALIZING, QueueData.StateSource.STATE_ERROR)) {
            val queue = seed().copy(queueState = state)
            assertSame(queue, queue.initializeRadioSeed("seed", "seed"))
        }
        val empty = QueueData()
        assertSame(empty, empty.initializeRadioSeed("seed", "seed"))
        val playlist = seed().copy(data = QueueData.Data(listTracks = listOf(song("seed"), song("next"))))
        assertSame(playlist, playlist.initializeRadioSeed("seed", "seed"))
    }
}
