import CoreMedia
import Foundation

/// ScreenCaptureKit supplies mono LPCM at the requested rate. AST expects 80 ms of signed PCM16LE.
struct PCMFramer {
    static let sampleRate = 16_000
    static let samplesPerFrame = sampleRate * 80 / 1_000
    private var partial: [Int16] = []

    enum FormatError: Error { case unsupported }

    static func isSilent(_ pcm: Data) -> Bool {
        pcm.allSatisfy { $0 == 0 }
    }

    mutating func append(_ sample: CMSampleBuffer) throws -> [Data] {
        guard let format = sample.formatDescription?.audioStreamBasicDescription,
              format.mFormatID == kAudioFormatLinearPCM,
              format.mSampleRate == Double(Self.sampleRate),
              format.mChannelsPerFrame == 1,
              format.mFormatFlags & kAudioFormatFlagIsBigEndian == 0 else {
            throw FormatError.unsupported
        }
        return try sample.withAudioBufferList { list, _ in
            guard list.count == 1, let base = list[0].mData else { throw FormatError.unsupported }
            let bytes = UnsafeRawBufferPointer(start: base, count: Int(list[0].mDataByteSize))
            if format.mFormatFlags & kAudioFormatFlagIsFloat != 0, format.mBitsPerChannel == 32 {
                return append(bytes.bindMemory(to: Float.self))
            }
            if format.mFormatFlags & kAudioFormatFlagIsSignedInteger != 0, format.mBitsPerChannel == 16 {
                return frame(bytes.bindMemory(to: Int16.self))
            }
            throw FormatError.unsupported
        }
    }

    mutating func append(_ samples: some Sequence<Float>) -> [Data] {
        frame(samples.lazy.map { sample -> Int16 in
            guard sample.isFinite else { return 0 }
            return Int16(clamping: Int(max(-1, min(1, sample)) * 32_768))
        })
    }

    private mutating func frame(_ samples: some Sequence<Int16>) -> [Data] {
        var result: [Data] = []
        for sample in samples {
            partial.append(sample.littleEndian)
            if partial.count == Self.samplesPerFrame {
                result.append(partial.withUnsafeBytes { Data($0) })
                partial.removeAll(keepingCapacity: true)
            }
        }
        return result
    }
}
