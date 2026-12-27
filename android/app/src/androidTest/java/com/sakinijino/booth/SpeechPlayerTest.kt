package com.sakinijino.booth

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class SpeechPlayerTest {
    @Test fun streamsRealSentenceBeforeTheEndAndDrainsPlayback() {
        val bytes = InstrumentationRegistry.getInstrumentation().context.assets
            .open("sentence_001.ogg").use { it.readBytes() }
        val failed = AtomicBoolean()
        val done = CountDownLatch(1)
        val player = SpeechPlayer(0) {
            failed.set(true)
            done.countDown()
        }
        try {
            player.beginSentence()
            player.push(bytes.copyOfRange(0, 3000))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!failed.get() && player.framesWritten == 0L && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            assertTrue("First 3 KB should already produce PCM", player.framesWritten > 0)
            for (offset in 3000 until bytes.size step 3000) {
                player.push(bytes.copyOfRange(offset, minOf(bytes.size, offset + 3000)))
            }
            player.endSentence()
            player.drain { done.countDown() }
            assertTrue("AudioTrack did not drain", done.await(10, TimeUnit.SECONDS))
            assertFalse("Opus decoder or AudioTrack failed", failed.get())
            assertTrue("Expected ~2.88 s, got ${player.framesWritten} frames",
                player.framesWritten in 135000L..140000L)
        } finally {
            player.close()
        }
    }
}
