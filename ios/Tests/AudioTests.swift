import AVFoundation
import Testing
@testable import BoothCore

private func sampleBuffer(_ samples: [Float], rate: Double = 16_000) throws -> CMSampleBuffer {
    let format = try #require(AVAudioFormat(standardFormatWithSampleRate: rate, channels: 1))
    let block = try CMBlockBuffer(length: samples.count * MemoryLayout<Float>.size, flags: .assureMemoryNow)
    try samples.withUnsafeBytes { try block.replaceDataBytes(with: $0) }
    return try CMSampleBuffer(
        dataBuffer: block, formatDescription: format.formatDescription,
        numSamples: samples.count, presentationTimeStamp: .zero, packetDescriptions: []
    )
}

@Test func captureProducesOwned80msMonoPackets() throws {
    var framer = PCMFramer()
    let first = try framer.append(sampleBuffer([.nan, -1.2, 1, 0.5]))
    #expect(first.isEmpty)
    let packets = try framer.append(sampleBuffer(Array(repeating: 0, count: 2_556)))
    try #require(packets.count == 2)
    #expect(packets[0].count == 2_560)
    #expect(Array(packets[0].prefix(8)) == [0, 0, 0, 128, 255, 127, 0, 64])
    #expect(!PCMFramer.isSilent(packets[0]))
    #expect(PCMFramer.isSilent(packets[1]))
    #expect(throws: PCMFramer.FormatError.self) {
        _ = try framer.append(sampleBuffer([1], rate: 48_000))
    }
}

@Test func nativeOpusDecodingPreservesSentenceAcrossNetworkFragments() throws {
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    let ogg = try Data(contentsOf: root.appendingPathComponent("testdata/replay/sentence_001.ogg"))
    func decode(chunkSize: Int) throws -> [Float] {
        let decoder = OpusDecoder()
        var samples: [Float] = []
        for start in stride(from: 0, to: ogg.count, by: chunkSize) {
            try decoder.push(ogg[start..<min(ogg.count, start + chunkSize)]) { pcm in
                let channel = try #require(pcm.floatChannelData?[0])
                samples.append(contentsOf: UnsafeBufferPointer(start: channel, count: Int(pcm.frameLength)))
            }
        }
        return samples
    }
    let samples = try decode(chunkSize: 117)
    #expect(samples.count == 68_886) // (138084 final granule - 312 pre-skip) / 2
    #expect(samples.contains { abs($0) > 0.1 })
    let whole = try decode(chunkSize: ogg.count)
    #expect(samples.elementsEqual(whole))
}

@Test func rejectsInvalidOggBeforeTryingTheCodec() {
    #expect(throws: OpusDecoder.Failure.self) {
        try OpusDecoder().push(Data(repeating: 0, count: 27)) { _ in }
    }
}
