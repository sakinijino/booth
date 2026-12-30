@preconcurrency import AVFoundation

/// Incremental Ogg demuxer and native mono Opus decoder for one AST sentence.
/// Network messages need not end on a page or packet boundary.
final class OpusDecoder {
    enum Failure: Error { case malformedStream, unavailable }

    static let sampleRate = 24_000
    private var input = Data()
    private var packet = Data()
    private var packetNumber = 0
    private var skip = 0
    private var position = 0
    private var converter: AVAudioConverter?

    func push(_ bytes: Data, emit: (AVAudioPCMBuffer) throws -> Void) throws {
        input.append(bytes)
        while input.count >= 27 {
            let start = input.startIndex
            guard input.starts(with: "OggS".utf8), input[start + 4] == 0 else {
                throw Failure.malformedStream
            }
            var cursor = start + 27 + Int(input[start + 26])
            guard cursor <= input.endIndex else { return }
            let sizes = input[(start + 27)..<cursor]
            guard cursor + sizes.reduce(0, { $0 + Int($1) }) <= input.endIndex else { return }

            // Ogg granules and OpusHead pre-skip use 48 kHz, even with 24 kHz output.
            var limit = Int.max
            if input[start + 5] & 4 != 0 {
                let granule = input.withUnsafeBytes {
                    $0.loadUnaligned(fromByteOffset: 6, as: UInt64.self)
                }
                limit = Int(UInt64(littleEndian: granule) / 2)
            }
            for size in sizes {
                let next = cursor + Int(size)
                guard packet.count + Int(size) <= 65_536 else { throw Failure.malformedStream }
                packet.append(input[cursor..<next])
                cursor = next
                if size == 255 { continue }
                try consumePacket(limit: limit, emit: emit)
                packet.removeAll(keepingCapacity: true)
                packetNumber += 1
            }
            input.removeFirst(cursor - start)
        }
    }

    private func consumePacket(limit: Int, emit: (AVAudioPCMBuffer) throws -> Void) throws {
        switch packetNumber {
        case 0:
            guard packet.count >= 19, packet.starts(with: "OpusHead".utf8), packet[9] == 1 else {
                throw Failure.malformedStream
            }
            skip = (Int(packet[10]) + Int(packet[11]) * 256) / 2
        case 1:
            guard packet.starts(with: "OpusTags".utf8) else { throw Failure.malformedStream }
        default:
            guard !packet.isEmpty else { return }
            let duration = try Self.duration(packet)
            if converter == nil { converter = try Self.makeConverter(duration: duration) }
            guard let converter else { throw Failure.unavailable }
            let pcm = try decode(packet, duration: duration, using: converter)

            // Core Audio can already discard part of the leading encoder delay.
            position += duration
            let start = position - Int(pcm.frameLength)
            let first = max(skip, start)
            let length = min(position, limit) - first
            guard length > 0, let samples = pcm.floatChannelData?[0] else { return }
            if first > start {
                memmove(samples, samples + (first - start), length * MemoryLayout<Float>.size)
            }
            pcm.frameLength = AVAudioFrameCount(length)
            try emit(pcm)
        }
    }

    /// RFC 6716 §3.1, in frames at 24 kHz. A packet contains at most 120 ms.
    private static func duration(_ bytes: Data) throws -> Int {
        let toc = Int(bytes[0])
        let samples: Int
        if toc >= 128 {
            samples = 60 << ((toc >> 3) & 3)
        } else if toc >= 96 {
            samples = 240 << ((toc >> 3) & 1)
        } else {
            samples = min(1_440, 240 << ((toc >> 3) & 3))
        }
        let count: Int
        switch toc & 3 {
        case 0: count = 1
        case 3:
            guard bytes.count > 1 else { throw Failure.malformedStream }
            count = Int(bytes[1] & 63)
        default: count = 2
        }
        guard count > 0, samples * count <= 2_880 else { throw Failure.malformedStream }
        return samples * count
    }

    private static func makeConverter(duration: Int) throws -> AVAudioConverter {
        var description = AudioStreamBasicDescription(
            mSampleRate: Double(sampleRate), mFormatID: kAudioFormatOpus,
            mFormatFlags: 0, mBytesPerPacket: 0, mFramesPerPacket: UInt32(duration),
            mBytesPerFrame: 0, mChannelsPerFrame: 1, mBitsPerChannel: 0, mReserved: 0
        )
        guard let source = AVAudioFormat(streamDescription: &description),
              let target = AVAudioFormat(standardFormatWithSampleRate: Double(sampleRate), channels: 1),
              let converter = AVAudioConverter(from: source, to: target) else { throw Failure.unavailable }
        return converter
    }

    private func decode(_ bytes: Data, duration: Int, using converter: AVAudioConverter) throws -> AVAudioPCMBuffer {
        let source = AVAudioCompressedBuffer(
            format: converter.inputFormat, packetCapacity: 1, maximumPacketSize: bytes.count
        )
        source.packetDescriptions?.pointee = AudioStreamPacketDescription(
            mStartOffset: 0, mVariableFramesInPacket: UInt32(duration), mDataByteSize: UInt32(bytes.count)
        )
        source.packetCount = 1
        source.byteLength = UInt32(bytes.count)
        bytes.copyBytes(to: source.data.assumingMemoryBound(to: UInt8.self), count: bytes.count)
        guard let pcm = AVAudioPCMBuffer(
            pcmFormat: converter.outputFormat, frameCapacity: AVAudioFrameCount(duration)
        ) else { throw Failure.unavailable }
        var supplied = false
        var error: NSError?
        let status = converter.convert(to: pcm, error: &error) { _, state in
            guard !supplied else {
                state.pointee = .noDataNow
                return nil
            }
            supplied = true
            state.pointee = .haveData
            return source
        }
        guard status != .error else { throw Failure.malformedStream }
        return pcm
    }
}
