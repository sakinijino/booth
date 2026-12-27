package com.sakinijino.booth

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Opus decoding and AudioTrack writes have a dedicated serial worker. The network
 * reader must keep up with captions even when the service sends a burst of TTS.
 */
internal class SpeechPlayer(volume: Int, private val onError: () -> Unit) {
    private val worker = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(256),
        { task -> Thread(task, "Booth-Opus") }, { _, _ -> onError() }
    )
    @Volatile private var closed = false
    @Volatile private var gain = volume.coerceIn(0, 150)
    @Volatile var framesWritten = 0L
        private set
    private var stream: OggOpus? = null
    private var decoder: MediaCodec? = null
    private var track: AudioTrack? = null
    private var pts = 0L
    private val info = MediaCodec.BufferInfo()
    private val samples = ShortArray(5760) // 120 ms at the Opus decoder's 48 kHz output rate

    fun setVolume(percent: Int) {
        gain = percent.coerceIn(0, 150)
    }

    @Synchronized
    private fun enqueue(block: () -> Unit) {
        if (closed) return
        worker.execute {
            if (!closed) {
                try {
                    block()
                } catch (_: Exception) {
                    close()
                    onError()
                }
            }
        }
    }

    fun beginSentence() = enqueue {
        finishDecoder()
        stream = OggOpus { packet ->
            if (decoder == null) openDecoder(packet) else decode(packet)
        }
    }

    fun push(data: ByteArray) = enqueue {
        try {
            stream?.push(data)
        } catch (_: OggOpus.InvalidStream) {
            // Each sentence is independent. Ignore the damaged one and keep receiving captions.
            stream = null
            decoder?.release()
            decoder = null
        }
    }

    fun endSentence() = enqueue { finishDecoder() }

    fun drain(done: () -> Unit) = enqueue {
        finishDecoder()
        val output = track
        if (output != null) {
            while (!closed && (output.playbackHeadPosition.toLong() and 0xffffffffL) < framesWritten) {
                Thread.sleep(10)
            }
        }
        if (!closed) done()
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        worker.queue.clear()
        worker.execute {
            runCatching { decoder?.release() }
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.release() }
        }
        worker.shutdown()
    }

    private fun openDecoder(header: ByteArray) {
        val skip = (header[10].toInt() and 255) or ((header[11].toInt() and 255) shl 8)
        fun ns(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0, value)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(header))
            setByteBuffer("csd-1", ns(skip * 1_000_000_000L / 48_000))
            setByteBuffer("csd-2", ns(80_000_000L))
        }
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        decoder = codec
        codec.configure(format, null, null, 0)
        codec.start()
        pts = 0
    }

    private fun finishDecoder() {
        stream = null
        val codec = decoder ?: return
        decode(null)
        codec.release()
        decoder = null
    }

    private fun decode(packet: ByteArray?) {
        val codec = checkNotNull(decoder)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        var submitted = false
        while (!closed) {
            check(System.nanoTime() < deadline)
            if (!submitted) {
                val index = codec.dequeueInputBuffer(5_000)
                if (index >= 0) {
                    if (packet == null) {
                        codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        checkNotNull(codec.getInputBuffer(index)).put(packet)
                        codec.queueInputBuffer(index, 0, packet.size, pts, 0)
                        pts += durationUs(packet)
                    }
                    submitted = true
                }
            }
            when (val index = codec.dequeueOutputBuffer(info, if (packet == null) 5_000L else 1_000L)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> if (submitted && packet != null) return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
                    check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 48_000)
                }
                else -> if (index >= 0) {
                    try {
                        if (info.size > 0) play(checkNotNull(codec.getOutputBuffer(index)))
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    // RFC 6716 TOC. A packet may contain more than one frame.
    private fun durationUs(packet: ByteArray): Long {
        val toc = packet[0].toInt() and 255
        val duration = when {
            toc >= 128 -> 2500L shl ((toc shr 3) and 3)
            toc >= 96 -> 10000L shl ((toc shr 3) and 1)
            else -> (10000L shl ((toc shr 3) and 3)).coerceAtMost(60000L)
        }
        return duration * when (toc and 3) {
            0 -> 1
            3 -> packet[1].toInt() and 63
            else -> 2
        }
    }

    private fun openTrack(): AudioTrack {
        val channel = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val output = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setChannelMask(channel).setSampleRate(48_000)
                    .setEncoding(encoding).build()
            )
            .setBufferSizeInBytes(maxOf(9600, AudioTrack.getMinBufferSize(48_000, channel, encoding)))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = output
        output.play()
        return output
    }

    private fun play(buffer: ByteBuffer) {
        val pcm = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        val output = track ?: openTrack()
        while (!closed && pcm.hasRemaining()) {
            val size = minOf(pcm.remaining(), samples.size)
            pcm.get(samples, 0, size)
            val percent = gain
            if (percent != 100) for (index in 0 until size) {
                samples[index] = (samples[index] * percent / 100).coerceIn(-32768, 32767).toShort()
            }
            var offset = 0
            while (!closed && offset < size) {
                val n = output.write(samples, offset, size - offset, AudioTrack.WRITE_NON_BLOCKING)
                check(n >= 0)
                if (n == 0) Thread.sleep(5)
                offset += n
                framesWritten += n
            }
        }
    }
}
