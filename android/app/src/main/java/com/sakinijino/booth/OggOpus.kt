package com.sakinijino.booth

import okio.Buffer
import okio.ByteString.Companion.encodeUtf8

/** Incremental demuxer for one AST sentence. Both pages and packets can span responses. */
internal class OggOpus(private val emit: (ByteArray) -> Unit) {
    class InvalidStream : IllegalArgumentException()
    private fun validate(ok: Boolean) {
        if (!ok) throw InvalidStream()
    }

    private val input = Buffer()
    private val packet = Buffer()
    private var count = 0
    private val capture = "OggS".encodeUtf8()
    private val head = "OpusHead".encodeUtf8()
    private val tags = "OpusTags".encodeUtf8()

    fun push(bytes: ByteArray) {
        input.write(bytes)
        while (input.size >= 27) {
            validate(input.rangeEquals(0, capture) && input[4].toInt() == 0)
            val segments = input[26].toInt() and 255
            val header = 27L + segments
            if (input.size < header) return
            val sizes = IntArray(segments) { input[27L + it].toInt() and 255 }
            if (input.size < header + sizes.sum()) return
            input.skip(header)
            for (size in sizes) {
                validate(packet.size + size <= 65536)
                packet.write(input, size.toLong())
                if (size == 255) continue
                when (count++) {
                    0 -> {
                        validate(packet.size >= 19 && packet.rangeEquals(0, head) && packet[9].toInt() == 1)
                        emit(packet.readByteArray())
                    }
                    1 -> {
                        validate(packet.rangeEquals(0, tags))
                        packet.clear()
                    }
                    else -> if (packet.size > 0) emit(packet.readByteArray())
                }
            }
        }
    }
}
