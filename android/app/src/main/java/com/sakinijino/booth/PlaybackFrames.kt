package com.sakinijino.booth

/** Collect short AudioRecord reads into owned AST packets of mono PCM16. */
internal class PlaybackFrames {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_MS = 80
        const val BYTES = SAMPLE_RATE * FRAME_MS / 1_000 * 2
        private const val QUIET_FRAMES = (3_000 + FRAME_MS - 1) / FRAME_MS
    }

    var buffer = ByteArray(BYTES)
        private set
    var used = 0
        private set
    val remaining get() = BYTES - used
    private var quiet = 0
    var silenceChange: Boolean? = null
        private set

    fun advance(count: Int): ByteArray? {
        require(count in 0..remaining)
        used += count
        if (used < BYTES) return null
        val packet = buffer
        buffer = ByteArray(BYTES)
        used = 0
        val wasSilent = quiet == QUIET_FRAMES
        quiet = if (packet.all { it == 0.toByte() }) minOf(quiet + 1, QUIET_FRAMES) else 0
        silenceChange = (quiet == QUIET_FRAMES).takeIf { it != wasSilent }
        return packet
    }
}
