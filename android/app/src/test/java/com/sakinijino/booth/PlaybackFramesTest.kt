package com.sakinijino.booth

import org.junit.Assert.*
import org.junit.Test

class PlaybackFramesTest {
    @Test fun shortReadsPreserveBytesAndPacketOwnership() {
        val frames = PlaybackFrames()
        frames.buffer.fill(1, 0, 512)
        assertNull(frames.advance(512))
        assertEquals(512, frames.used)
        assertEquals(2048, frames.remaining)
        frames.buffer.fill(2, frames.used)
        val first = frames.advance(frames.remaining)
        frames.buffer.fill(3)
        assertArrayEquals(ByteArray(2560) { if (it < 512) 1 else 2 }, first)
        assertEquals(0, frames.used)
        assertEquals(2560, frames.remaining)
    }

    @Test fun silenceNotifiesOnlyOnTransitions() {
        val frames = PlaybackFrames()
        fun feed(sample: Byte = 0): Boolean? {
            frames.buffer[50] = sample
            frames.advance(frames.remaining)
            return frames.silenceChange
        }
        repeat(37) { assertNull(feed()) }
        assertEquals(true, feed())
        repeat(38) { assertNull(feed()) }
        assertEquals(false, feed(-1))
        assertNull(feed(1))
    }
}
