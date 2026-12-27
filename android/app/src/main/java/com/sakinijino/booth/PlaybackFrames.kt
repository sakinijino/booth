package com.sakinijino.booth

/** Collect short AudioRecord reads into owned 100 ms packets of 16 kHz mono PCM16. */
internal class PlaybackFrames {
    companion object {
        const val BYTES = 3_200
        private const val QUIET_FRAMES = 30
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
