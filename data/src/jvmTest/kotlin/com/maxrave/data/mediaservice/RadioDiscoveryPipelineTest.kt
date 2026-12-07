package com.maxrave.data.mediaservice

import com.maxrave.data.mapping.toTrack
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.SongsResult
import com.maxrave.domain.repository.*
import com.maxrave.domain.recommendation.*
import com.maxrave.domain.utils.Resource
import com.maxrave.kotlinytmusicscraper.models.SongItem
import com.maxrave.kotlinytmusicscraper.models.Artist
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.lang.reflect.Proxy
import kotlin.test.*

class RadioDiscoveryPipelineTest {
    private fun track(id: String, title: String=id, artist: String="Artist") = SongItem(id,title,listOf(Artist(artist,"artist")),duration=200,thumbnail="https://example.invalid/x").toTrack()
    private fun <T> proxy(type: Class<T>, answer: (String, Array<out Any?>?) -> Any?): T = type.cast(Proxy.newProxyInstance(type.classLoader,arrayOf(type)) { _,method,args -> answer(method.name,args) })
    private fun songs(fetch: (String,Array<out Any?>?) -> Any?)=proxy(SongRepository::class.java,fetch)
    private fun search(fetch: (String) -> List<Track> = {emptyList()})=proxy(SearchRepository::class.java) { _,args ->
        flowOf(Resource.Success(ArrayList(fetch(args!![0] as String).map { t -> SongsResult(t.album,t.artists,null,t.duration,t.durationSeconds,null,t.isExplicit,null,t.thumbnails,t.title,t.videoId,t.videoType,"") })))
    }

    @Test fun realMapperCandidatesAreAcceptedAndRejectionProvenanceIsLogged() = runBlocking {
        val old=track("old","Old recording")
        val guard=RadioDuplicateGuard().apply { remember(old,persistent=true) }
        val logs=mutableListOf<String>()
        val repo=songs { _,_ -> flowOf(Resource.Success(listOf(track("new"),track("new"),track("alt","new (Official Audio)"),old,track("old-alt","Old recording (Lyrics)")) to null)) }
        val result=RadioDiscovery(repo,search(),guard) { _,detail -> logs+=detail }.discover(track("seed"),emptyList(),"Similar",PersonalRadioRanker.TasteSnapshot(),true,limit=1)
        assertEquals(listOf("new"),result.tracks.map { it.videoId })
        assertTrue(logs.any { "exactId=2" in it && "normalizedRecording=2" in it && "persistentHistory=2" in it })
    }

    @Test fun saturatedHistoryStillFollowsContinuationWithoutReplayingIt() = runBlocking {
        val seed=track("seed")
        val tokens=mutableListOf<String>()
        val repo=songs { method,args ->
            if(method=="getContinueTrack") { tokens+=args!![1] as String; flowOf(arrayListOf(track("fresh")) to "same-token") }
            else flowOf(Resource.Success(listOf(seed) to "same-token"))
        }
        val result=RadioDiscovery(repo,search(),RadioDuplicateGuard()).discover(seed,listOf(seed),"Similar",PersonalRadioRanker.TasteSnapshot(),true,maxRequests=4)
        assertEquals(listOf("fresh"),result.tracks.map { it.videoId })
        assertEquals(1,tokens.size)
        assertTrue(result.requests<=4)
    }

    @Test fun moodFailureExpandsRelatedArtistsWithoutMixingSimilarSongs() = runBlocking {
        val queries=mutableListOf<String>()
        val repo=songs { _,_ -> flowOf(Resource.Success(listOf(track("discovery-only","Neighbour","Related artist")) to null)) }
        val searching=search { query -> queries+=query; if(query.startsWith("Related artist")) listOf(track("mood-match","Chill match","Related artist")) else emptyList() }
        val result=RadioDiscovery(repo,searching,RadioDuplicateGuard()).discover(track("seed"),emptyList(),"Chill",PersonalRadioRanker.TasteSnapshot(),true,limit=1)
        assertEquals(listOf("mood-match"),result.tracks.map { it.videoId })
        assertTrue(queries.all { "chill music" in it })
    }

    @Test fun providerOutageHasFiniteBudgetAndPreservesPartialResults() = runBlocking {
        val repo=songs { _,_ -> flowOf(Resource.Error<Pair<List<Track>,String?>>("offline")) }
        val result=RadioDiscovery(repo,search { emptyList() },RadioDuplicateGuard()).discover(track("seed"),emptyList(),"Similar",PersonalRadioRanker.TasteSnapshot(),true,maxRequests=3,budgetMs=1000)
        assertTrue(result.tracks.isEmpty()); assertTrue(result.errors>0); assertTrue(result.requests<=3)
    }
}
