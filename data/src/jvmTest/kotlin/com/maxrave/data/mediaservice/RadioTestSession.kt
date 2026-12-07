package com.maxrave.data.mediaservice

import com.maxrave.common.Config.SERVICE_SCOPE
import com.maxrave.data.db.MusicDatabase
import com.maxrave.data.di.*
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.*
import com.maxrave.kotlinytmusicscraper.YouTube
import com.maxrave.kotlinytmusicscraper.models.YouTubeLocale
import com.simpmusic.media_jvm.di.loadDesktopPlayerModule
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.koin.core.context.*
import org.koin.core.qualifier.named
import java.nio.file.Files
import java.io.File

/** Full real desktop data/player stack; profile is isolated before any singleton opens. */
internal class RadioTestSession(beforePlayer: (org.koin.core.Koin) -> Unit = {}) {
    val home: File = Files.createTempDirectory("rishify-radio-p0-").toFile()
    private val previousHome = System.getProperty("user.home")
    val koin: org.koin.core.Koin
    val settings: DataStoreManager
    val songs: SongRepository
    val search: SearchRepository
    val youtube: YouTube
    val scope: CoroutineScope
    val handler: JvmMediaPlayerHandlerImpl
    init {
        System.setProperty("user.home", home.absolutePath)
        System.setProperty("rishify.testProfile", "true")
        koin = startKoin { modules(databaseModule) }.koin
        loadDesktopPlayerModule()
        loadKoinModules(repositoryModule)
        youtube = koin.get<YouTube>().apply { locale = YouTubeLocale("IN", "en") }
        settings = koin.get(); songs = koin.get(); search = koin.get()
        scope = koin.get(named(SERVICE_SCOPE))
        beforePlayer(koin)
        loadKoinModules(mediaHandlerModule)
        handler = koin.get<MediaPlayerHandler>() as JvmMediaPlayerHandlerImpl
        handler.player.volume = 0f
    }
    suspend fun <T> action(block: suspend () -> T): T = withContext(scope.coroutineContext.minusKey(Job)) { block() }
    fun nativePlayer() = (handler.player as com.simpmusic.media_jvm.mpv.MpvPlayerAdapter).getCurrentPlayer()
    suspend fun idle() {
        val mutex = handler.javaClass.getDeclaredField("radioMutex").apply { isAccessible=true }.get(handler) as Mutex
        withTimeout(65_000) { while (mutex.isLocked) delay(50) }
    }
    suspend fun close() {
        runCatching { action { handler.release(); handler.player.release() } }
        scope.cancel()
        koin.get<MusicDatabase>().close()
        stopKoin()
        System.setProperty("user.home", previousHome)
    }
}
