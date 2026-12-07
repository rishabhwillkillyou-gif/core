package com.maxrave.domain.recommendation

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Artist
import kotlin.coroutines.*
import kotlin.test.*

class RadioDuplicateGuardTest {
    private fun track(id: String, title: String = "Song", artist: String = "Artist", seconds: Int? = 200) =
        Track(null, listOf(Artist("artist", artist)), null, seconds, true, false, null, null, title, id, null, null, null, null)

    @Test fun exactIdsAreBlockedDespiteMetadataChanges() {
        val guard = RadioDuplicateGuard().apply { remember(track("a")) }
        assertTrue(guard.filter(listOf(track("a", "Different")), emptyList(), 15).isEmpty())
    }
    @Test fun alternateUploadsCollapse() {
        val guard = RadioDuplicateGuard().apply { remember(track("a", "Artist - Song (Official Music Video)")) }
        assertTrue(guard.filter(listOf(track("b", "SONG [Lyrics]", "Artist - Topic", 204)), emptyList(), 15).isEmpty())
    }
    @Test fun performancesRemainDistinct() {
        val guard = RadioDuplicateGuard().apply { remember(track("a")) }
        val versions = listOf("Live at Wembley", "Acoustic", "Instrumental", "Remix", "Cover", "Slowed", "Demo", "Remastered 2024")
            .mapIndexed { i, version -> track("v$i", "Song ($version)") }
        assertEquals(versions, guard.filter(versions, emptyList(), 15))
    }
    @Test fun differentArtistsAndLongVersionsRemainDistinct() {
        val guard = RadioDuplicateGuard().apply { remember(track("a")) }
        assertEquals(2, guard.filter(listOf(track("b", artist="Another"), track("c", seconds=260)), emptyList(), 15).size)
    }
    @Test fun unknownArtistsAreNotCollapsed() {
        val guard = RadioDuplicateGuard().apply { remember(track("a", artist="")) }
        assertEquals(1, guard.filter(listOf(track("b", artist="")), emptyList(), 15).size)
    }
    @Test fun albumMetadataPreservesUnlabelledLiveVersions() {
        val guard = RadioDuplicateGuard().apply { remember(track("studio")) }
        val live = track("live").copy(album=com.maxrave.domain.data.model.searchResult.songs.Album("live-album", "Live at Wembley"))
        assertEquals(listOf(live), guard.filter(listOf(live), emptyList(), 15))
    }
    @Test fun upcomingAndWithinBatchAreBothDeduplicated() {
        val accepted = RadioDuplicateGuard().filter(listOf(track("a"), track("b", "Song (Official Audio)"), track("c", "Other")), listOf(track("queued", "Other")), 15)
        assertEquals(listOf("a"), accepted.map { it.videoId })
    }
    @Test fun historySurvivesQueueReplacement() {
        val guard = RadioDuplicateGuard().apply { remember(track("played")) }
        repeat(3) { assertTrue(guard.filter(listOf(track("alternate")), emptyList(), 15).isEmpty()) }
    }
    @Test fun missingDurationCanMatchKnownRecording() {
        assertTrue(RecordingIdentity.same(RecordingIdentity.key(track("a")), RecordingIdentity.key(track("b", seconds=null))))
    }
    @Test fun unicodeTitlesAreHandled() {
        val guard = RadioDuplicateGuard().apply { remember(track("a", "दिल से (Official Audio)", "ए आर रहमान")) }
        assertTrue(guard.filter(listOf(track("b", "दिल से [Lyrics]", "ए आर रहमान")), emptyList(), 15).isEmpty())
    }
    @Test fun blankIdsAreExcludedButMapperAvailabilityIsNotPlayability() {
        assertEquals(listOf("a"), RadioDuplicateGuard().filter(listOf(track(""), track("a").copy(isAvailable=false)), emptyList(), 15).map { it.videoId })
    }
    @Test fun limitsAreHonoured() {
        assertEquals(2, RadioDuplicateGuard().filter((1..20).map { track("$it", "Song $it") }, emptyList(), 2).size)
    }
    private fun <T> immediate(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(value: Result<T>) { result = value }
        })
        return checkNotNull(result).getOrThrow()
    }
    @Test fun exhaustionHasABoundedRequestBudget() = immediate {
        val seed = track("seed")
        val result = RadioReplenisher(RadioDuplicateGuard()).replenish(seed, listOf(seed), maxRequests=4) { listOf(seed) }
        assertEquals(1, result.requests)
        assertTrue(result.exhausted)
        assertTrue(result.tracks.isEmpty())
    }
    @Test fun insufficientBatchesExploreWithoutRepeating() = immediate {
        var calls=0
        val result = RadioReplenisher(RadioDuplicateGuard()).replenish(track("seed"), listOf(track("seed")), limit=3, maxRequests=4) {
            calls++
            listOf(track("a$calls", "Song $calls", "Artist $calls"), track("duplicate", "Song 1", "Artist 1"))
        }
        assertEquals(3, result.tracks.size)
        assertEquals(3, calls)
        assertFalse(result.exhausted)
    }
    @Test fun providerErrorsDoNotRetryForever() {
        var calls=0
        assertFailsWith<IllegalStateException> {
            immediate { RadioReplenisher(RadioDuplicateGuard()).replenish(track("seed"), emptyList()) { calls++; error("offline") } }
        }
        assertEquals(1, calls)
    }
}
