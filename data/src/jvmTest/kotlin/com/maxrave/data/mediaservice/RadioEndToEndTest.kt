package com.maxrave.data.mediaservice

import com.maxrave.common.Config.SONG_CLICK
import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.extension.toGenericMediaItem
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.recommendation.RecordingIdentity
import com.maxrave.domain.utils.toTrack
import com.maxrave.data.mapping.toTrack
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.SongItem
import com.maxrave.kotlinytmusicscraper.models.Artist
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.http.URLProtocol
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.lang.reflect.Proxy
import kotlin.test.*

/** HTTP fixture -> real scraper -> repository mapper -> live handler -> real libmpv queue. */
class RadioEndToEndTest {
    @Test fun singleSeedRefreshAndManualReplaySurviveRealMappedRecommendations() = runBlocking {
        val requests = AtomicInteger()
        val audio = ByteBuffer.allocate(44+16000*2*60).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(capacity()-8); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(capacity()-44)
        }.array()
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0).apply {
            this.executor=executor
            createContext("/") { exchange ->
                val isAudio = exchange.requestURI.path == "/audio"
                val body = if (isAudio) audio else response(requests.incrementAndGet()).toByteArray()
                exchange.requestBody.close()
                exchange.responseHeaders.add("Content-Type",if(isAudio) "audio/wav" else "application/json")
                exchange.sendResponseHeaders(200,body.size.toLong())
                runCatching { exchange.responseBody.use { it.write(body) } }
            }
            start()
        }
        val session = RadioTestSession { koin ->
            val youtube=koin.get<YouTube>()
            val ytmusic=youtube.javaClass.getDeclaredField("ytMusic").apply { isAccessible=true }.get(youtube)
            val client=ytmusic.javaClass.getDeclaredField("httpClient").apply { isAccessible=true }.get(ytmusic) as HttpClient
            client.plugin(HttpSend).intercept { request ->
                request.url.protocol=URLProtocol.HTTP; request.url.host="127.0.0.1"; request.url.port=server.address.port
                execute(request)
            }
            val stream=StreamRepository::class.java.cast(Proxy.newProxyInstance(StreamRepository::class.java.classLoader,arrayOf(StreamRepository::class.java)) { _,method,args ->
                when(method.name) {
                    "getNewFormat" -> flowOf(NewFormatEntity(args!![0] as String,140,"audio/wav",null,null,16000,audio.size.toLong(),null,60,null,null,null,cpn=null,audioUrl="http://127.0.0.1:${server.address.port}/audio"))
                    "invalidateFormat" -> Unit
                    else -> emptyFlow<String?>()
                }
            })
            loadKoinModules(module { single<StreamRepository> { stream } })
        }
        try {
            session.settings.setEndlessQueue(true)
            // Assert the actual repository mapping that all earlier synthetic policy tests missed.
            val mapped = session.songs.getRelatedData("seed").last().data!!.first
            assertTrue(mapped.isNotEmpty()); assertTrue(mapped.all { !it.isAvailable })
            val seed=SongItem("seed","KHUDAYA VE",listOf(Artist("Salim Merchant","artist")),duration=200,thumbnail="https://example.invalid/seed.jpg").toTrack()
            session.settings.setEndlessQueue(false)
            val beforeAlbum = requests.get()
            val albumSeed = seed.copy(videoId="album-seed")
            session.action {
                session.handler.setQueueData(QueueData.Data(listTracks=listOf(albumSeed),playlistType=PlaylistType.ALBUM))
                session.handler.addMediaItem(albumSeed.toGenericMediaItem(), true)
            }
            withTimeout(15_000) { while((session.nativePlayer()?.time ?: 0)<500)delay(50) }
            session.idle()
            assertEquals(1,session.handler.queueData.value.data.listTracks.size)
            assertEquals(beforeAlbum,requests.get(),"An unrequested single-item album started Radio")
            session.settings.setEndlessQueue(true)
            val albumNative = session.nativePlayer()
            session.action {
                session.handler.setQueueData(QueueData.Data(listTracks=listOf(seed),firstPlayedTrack=seed))
                session.handler.loadMediaItem(seed,SONG_CLICK)
            }
            withTimeout(20_000) { session.handler.queueData.first { it.data.listTracks.size>1 } }
            session.idle()
            withTimeout(15_000) { while(session.nativePlayer() === albumNative || (session.nativePlayer()?.time ?: 0)<500)delay(50) }
            val before=session.handler.player.currentPosition
            val old=session.handler.queueData.value.data.listTracks.map { it.videoId }.toSet()
            assertTrue(session.handler.refreshRadio())
            val queue=session.handler.queueData.value.data.listTracks
            assertEquals("seed",session.handler.player.currentMediaItem?.mediaId)
            assertTrue(session.handler.player.currentPosition>=before-500)
            assertTrue(queue.drop(1).any { it.videoId !in old })
            for(i in queue.indices)for(j in 0 until i)assertFalse(RecordingIdentity.same(RecordingIdentity.key(queue[i]),RecordingIdentity.key(queue[j])))
            val manual=queue.last()
            assertTrue(session.handler.moveQueuedTrackNext(queue.lastIndex,manual.videoId))
            assertEquals(manual.videoId,session.handler.queueData.value.data.listTracks[1].videoId)
            assertTrue(session.handler.refreshRadio())
            assertEquals(manual.videoId,session.handler.queueData.value.data.listTracks[1].videoId)
            session.handler.playNext(seed)
            assertEquals("seed",session.handler.queueData.value.data.listTracks[1].videoId)
            assertTrue(requests.get() in 2..40,"Unbounded provider requests: ${requests.get()}")
        } finally { session.close(); server.stop(0); executor.shutdownNow() }
    }

    private fun response(batch: Int): String {
        fun row(id: String,title: String,artist: String) = """{"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"$title"}]},"lengthText":{"runs":[{"text":"3:20"}]},"longBylineText":{"runs":[{"text":"$artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UC$artist"}}}]},"selected":false,"thumbnail":{"thumbnails":[{"url":"https://example.invalid/cover.jpg","width":60,"height":60}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"$id"}}}}"""
        val tracks=(0..7).map { row("batch$batch-$it","Song $batch $it","Artist${it%4}") }
        val duplicate=row("alternate-$batch","Song $batch 0 (Official Audio)","Artist0")
        return """{"contents":{},"continuationContents":{"playlistPanelContinuation":{"contents":[${(tracks+tracks.first()+duplicate).joinToString(",")}],"continuations":[{"nextRadioContinuationData":{"continuation":"page$batch"}}]}}}"""
    }
}
