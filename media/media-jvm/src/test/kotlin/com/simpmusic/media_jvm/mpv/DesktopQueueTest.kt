package com.simpmusic.media_jvm.mpv

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.StreamRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import kotlin.test.*

class DesktopQueueTest {
    private fun <T> proxy(type: Class<T>, answer: (String) -> Any?): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ -> answer(method.name) },
    )
    private fun <T> runQueueTest(block: suspend (MpvPlayerAdapter) -> T): T = runBlocking {
        val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val settings = proxy(DataStoreManager::class.java) { name ->
            when (name) {
                "getCrossfadeDuration" -> flowOf(5000)
                else -> flowOf(DataStoreManager.FALSE)
            }
        }
        val stream = proxy(StreamRepository::class.java) { emptyFlow<String?>() }
        try {
            val adapter = MpvPlayerAdapter(scope, settings, stream)
            withContext(dispatcher) {
                val field = adapter.javaClass.getDeclaredField("playlist").apply { isAccessible=true }
                @Suppress("UNCHECKED_CAST") val list = field.get(adapter) as MutableList<GenericMediaItem>
                list.addAll(listOf("a", "playing", "c", "d").map { GenericMediaItem.EMPTY.copy(mediaId=it, uri=it) })
                adapter.javaClass.getDeclaredField("localCurrentMediaItemIndex").apply { isAccessible=true }.setInt(adapter, 1)
            }
            block(adapter)
        } finally { scope.cancel(); dispatcher.close() }
    }
    @Test fun queuedPlayNextMovesWithoutRestartingCurrentItem() = runQueueTest { player ->
        assertTrue(player.moveNextAtomically(listOf("a","playing","c","d"), 1, 3))
        assertEquals(listOf("a","playing","d","c"), player.getCurrentMediaTimeLine().map { it.mediaId })
        assertEquals("playing", player.currentMediaItem?.mediaId)
        assertEquals(1, player.currentMediaItemIndex)
    }
    @Test fun movingHistoryTrackKeepsPlayingIdentity() = runQueueTest { player ->
        assertTrue(player.moveNextAtomically(listOf("a","playing","c","d"), 1, 0))
        assertEquals(listOf("playing","a","c","d"), player.getCurrentMediaTimeLine().map { it.mediaId })
        assertEquals("playing", player.currentMediaItem?.mediaId)
    }
    @Test fun staleQueueCannotMoveOrReplaceAnything() = runQueueTest { player ->
        assertFalse(player.moveNextAtomically(listOf("stale"), 1, 3))
        assertFalse(player.replaceUpcomingAtomically(listOf("stale"), 1, emptyList()))
        assertEquals(listOf("a","playing","c","d"), player.getCurrentMediaTimeLine().map { it.mediaId })
    }
    @Test fun refreshPreservesCurrentAndAllowsManualReplay() = runQueueTest { player ->
        val upcoming = listOf("playing", "fresh").map { GenericMediaItem.EMPTY.copy(mediaId=it, uri=it) }
        assertTrue(player.replaceUpcomingAtomically(listOf("a","playing","c","d"), 1, upcoming))
        assertEquals(listOf("a","playing","playing","fresh"), player.getCurrentMediaTimeLine().map { it.mediaId })
        assertEquals("playing", player.currentMediaItem?.mediaId)
        assertEquals(1, player.currentMediaItemIndex)
    }
}
