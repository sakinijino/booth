package com.sakinijino.booth

import org.junit.Assert.*
import org.junit.Test

class PlaybackFramesTest {
    @Test fun shortReadsPreserveBytesAndPacketOwnership() {
        val frames = PlaybackFrames()
        frames.buffer.fill(1, 0, 512)
        assertNull(frames.advance(512))
        assertEquals(512, frames.used)
        assertEquals(2688, frames.remaining)
        frames.buffer.fill(2, frames.used)
        val first = frames.advance(frames.remaining)
        frames.buffer.fill(3)
        assertArrayEquals(ByteArray(3200) { if (it < 512) 1 else 2 }, first)
        assertEquals(0, frames.used)
        assertEquals(3200, frames.remaining)
    }

    @Test fun silenceNotifiesOnlyOnTransitions() {
        val frames = PlaybackFrames()
        fun feed(sample: Byte = 0): Boolean? {
            frames.buffer[50] = sample
            frames.advance(3200)
            return frames.silenceChange
        }
        repeat(29) { assertNull(feed()) }
        assertEquals(true, feed())
        repeat(30) { assertNull(feed()) }
        assertEquals(false, feed(-1))
        assertNull(feed(1))
    }
}
