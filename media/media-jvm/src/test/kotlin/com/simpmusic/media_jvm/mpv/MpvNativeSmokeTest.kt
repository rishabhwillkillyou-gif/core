package com.simpmusic.media_jvm.mpv

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.*
import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.StreamRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Real bundled Windows libmpv, silent local PCM; independent of YouTube and personal files. */
class MpvNativeSmokeTest {
    @Test fun adapterRecoversAfterHttpConnectionDropsBeforeStreamHeaderCompletes() = runBlocking {
        val audio=java.io.File(silence()).readBytes()
        val requests=java.util.concurrent.atomic.AtomicInteger()
        val dropped=java.util.concurrent.atomic.AtomicBoolean()
        val server=com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
        // MPV can probe metadata and request a new byte range before draining the first
        // connection. A single-thread HTTP fixture would deadlock those valid requests.
        val serverExecutor=java.util.concurrent.Executors.newCachedThreadPool { task -> Thread(task,"radio-test-http").apply { isDaemon=true } }
        server.executor=serverExecutor
        server.createContext("/audio.wav") { exchange ->
            requests.incrementAndGet()
            val offset=exchange.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
            exchange.responseHeaders.set("Accept-Ranges","bytes")
            exchange.responseHeaders.set("Content-Type","audio/wav")
            exchange.responseHeaders.set("Connection","close")
            if (offset>0) exchange.responseHeaders.set("Content-Range","bytes $offset-${audio.lastIndex}/${audio.size}")
            val drop=dropped.compareAndSet(false,true)
            println("HTTP fixture request=${requests.get()} method=${exchange.requestMethod} range=${exchange.requestHeaders.getFirst("Range")} offset=$offset drop=$drop")
            try {
                exchange.sendResponseHeaders(if(offset>0) 206 else 200,(audio.size-offset).toLong())
                exchange.responseBody.use { output -> output.write(audio,offset,if(drop) minOf(65536,audio.size-offset) else audio.size-offset) }
            } catch (_: java.io.IOException) {
                // Deliberately advertise the full body, then sever the first response early.
            } finally { exchange.close() }
        }
        server.start()
        val dispatcher=java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope=CoroutineScope(dispatcher+SupervisorJob())
        val settings=DataStoreManager::class.java.cast(java.lang.reflect.Proxy.newProxyInstance(DataStoreManager::class.java.classLoader,arrayOf(DataStoreManager::class.java)) { _, method, _ ->
            if(method.name=="getCrossfadeDuration") flowOf(5000) else flowOf(DataStoreManager.FALSE)
        })
        val url="http://127.0.0.1:${server.address.port}/audio.wav"
        val format=NewFormatEntity("network-test",140,"audio/wav",null,null,44100,audio.size.toLong(),null,12,null,null,null,cpn=null,audioUrl=url)
        val stream=StreamRepository::class.java.cast(java.lang.reflect.Proxy.newProxyInstance(StreamRepository::class.java.classLoader,arrayOf(StreamRepository::class.java)) { _, method, _ ->
            when(method.name) {
                "getNewFormat" -> flowOf(format)
                "invalidateFormat" -> Unit
                "is403Url" -> error("Redundant preflight must never run")
                else -> emptyFlow<String?>()
            }
        })
        val player=MpvPlayerAdapter(scope,settings,stream)
        try {
            player.volume=0f
            player.setMediaItem(GenericMediaItem.EMPTY.copy(mediaId="network-test",uri="network-test"))
            val deadline=System.nanoTime()+45_000_000_000L
            while((requests.get()<2 || player.currentPosition<=2000) && System.nanoTime()<deadline) delay(50)
            assertTrue(requests.get()>=2 && player.currentPosition>2000,"Adapter recovery: requests=${requests.get()}, time=${player.currentPosition}, duration=${player.duration}")
            assertTrue(dropped.get())
            assertEquals("network-test",player.currentMediaItem?.mediaId)
            assertTrue(player.duration>=11000)
        } finally { player.release(); delay(250); scope.cancel(); dispatcher.close(); server.stop(0); serverExecutor.shutdownNow() }
    }
    private fun silence(): String {
        val sampleRate=44100
        val bytes=sampleRate * 2 * 12
        val wav=ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36+bytes).put("WAVEfmt ".toByteArray()).putInt(16)
        wav.putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate*2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(bytes)
        return Files.createTempFile("rishify-silent-native", ".wav").toFile().apply { writeBytes(wav.array()) }.absolutePath
    }
    private fun waitUntil(check: () -> Boolean) {
        val deadline=System.nanoTime()+10_000_000_000L
        while (!check() && System.nanoTime()<deadline) Thread.sleep(25)
        assertTrue(check(), "Native player did not reach the requested state within 10 seconds")
    }
    @Test fun realMpvLoadsSeeksReplaysAndAppliesTenBandEqualizer() {
        val player=assertNotNull(MpvPlayer.create())
        try {
            player.setMasterVolume(0)
            player.loadFile(silence(), false)
            waitUntil { player.length >= 11000 && player.time > 200 }
            assertTrue(player.setEqualizer(listOf(2f,1f,0f,-1f,-2f,0f,1f,2f,1f,0f), -4f), "10-band native filter rejected")
            val first=player.time
            waitUntil { player.time > first+200 }
            player.pause()
            player.seekTo(4000)
            waitUntil { player.time in 3900..4300 }
            player.play()
            waitUntil { player.time > 4500 }
            player.pause()
            player.seekTo(0)
            player.play()
            waitUntil { player.time in 100..2000 }
            assertTrue(player.setEqualizer(emptyList(), 0f), "EQ bypass rejected")
            player.setLooping(true)
            player.seekTo(11500)
            waitUntil { player.time in 100..2000 }
            player.setLooping(false)
        } finally { player.release() }
        assertTrue(player.isReleased)
    }
}
