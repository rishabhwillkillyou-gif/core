package com.simpmusic.media_jvm.mpv

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.*

/** Real bundled Windows libmpv, silent local PCM; independent of YouTube and personal files. */
class MpvNativeSmokeTest {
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
