import AVFoundation
import CoreGraphics

// Owner: stage, then integrator. The clip writer behind `--uitest-fake-recorder` and the render test of
// TakeFramerTests (docs/ipad-native.md, section 4.6). The signature is fixed.

#if DEBUG
enum TakeFixture {
    enum WriteError: Error {
        /// The writer could not be set up or did not finish.
        case failed
        /// The inputs stopped taking data for too long.
        case timedOut
    }

    static let frameRate: Int32 = 30
    static let sampleRate: Double = 44_100

    /// AVAssetWriter: H.264 video of `pixelSize` at 30 fps with one AAC audio track, `duration` seconds long.
    /// The picture is moving colour bars and the sound a 440 Hz tone.
    static func write(to url: URL, pixelSize: CGSize, duration: TimeInterval) async throws {
        try? FileManager.default.removeItem(at: url)
        let width = max(2, Int(pixelSize.width.rounded()) / 2 * 2)
        let height = max(2, Int(pixelSize.height.rounded()) / 2 * 2)
        let writer = try AVAssetWriter(outputURL: url, fileType: .mp4)

        let video = AVAssetWriterInput(mediaType: .video, outputSettings: [
            AVVideoCodecKey: AVVideoCodecType.h264,
            AVVideoWidthKey: width,
            AVVideoHeightKey: height,
        ])
        video.expectsMediaDataInRealTime = false
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: width,
            kCVPixelBufferHeightKey as String: height,
        ])
        let audio = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatMPEG4AAC,
            AVSampleRateKey: sampleRate,
            AVNumberOfChannelsKey: 1,
            AVEncoderBitRateKey: 64_000,
        ])
        audio.expectsMediaDataInRealTime = false
        guard writer.canAdd(video), writer.canAdd(audio) else { throw WriteError.failed }
        writer.add(video)
        writer.add(audio)
        guard writer.startWriting() else { throw writer.error ?? WriteError.failed }
        writer.startSession(atSourceTime: .zero)

        let frames = max(1, Int((duration * Double(frameRate)).rounded()))
        let samples = max(1, Int((duration * sampleRate).rounded()))
        guard let format = audioFormat() else { throw WriteError.failed }
        var frame = 0
        var sample = 0
        var idleSince = Date()
        // The writer interleaves its inputs, so both are fed as they become ready.
        while frame < frames || sample < samples {
            if writer.status == .failed { throw writer.error ?? WriteError.failed }
            var progressed = false
            if frame < frames, video.isReadyForMoreMediaData {
                guard let buffer = pixelBuffer(pool: adaptor.pixelBufferPool, width: width, height: height, frame: frame),
                      adaptor.append(buffer, withPresentationTime: CMTime(value: CMTimeValue(frame), timescale: frameRate))
                else { throw writer.error ?? WriteError.failed }
                frame += 1
                if frame == frames { video.markAsFinished() }
                progressed = true
            }
            if sample < samples, audio.isReadyForMoreMediaData {
                let count = min(1024, samples - sample)
                guard let buffer = toneBuffer(format: format, start: sample, count: count), audio.append(buffer)
                else { throw writer.error ?? WriteError.failed }
                sample += count
                if sample == samples { audio.markAsFinished() }
                progressed = true
            }
            if progressed {
                idleSince = Date()
            } else {
                if Date().timeIntervalSince(idleSince) > 20 { throw WriteError.timedOut }
                try await Task.sleep(nanoseconds: 2_000_000)
            }
        }
        await writer.finishWriting()
        guard writer.status == .completed else { throw writer.error ?? WriteError.failed }
    }

    /// Eight vertical colour bars that move one bar width per second.
    private static func pixelBuffer(pool: CVPixelBufferPool?, width: Int, height: Int, frame: Int) -> CVPixelBuffer? {
        var buffer: CVPixelBuffer?
        if let pool {
            CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer)
        } else {
            CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, nil, &buffer)
        }
        guard let buffer else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        guard let base = CVPixelBufferGetBaseAddress(buffer) else { return nil }
        let rowBytes = CVPixelBufferGetBytesPerRow(buffer)
        let colours: [(UInt8, UInt8, UInt8)] = [
            (255, 255, 255), (0, 255, 255), (255, 255, 0), (0, 255, 0),
            (255, 0, 255), (0, 0, 255), (255, 0, 0), (40, 40, 40),
        ]
        let barWidth = max(1, width / colours.count)
        let shift = frame * barWidth / Int(frameRate)
        var row = [UInt8](repeating: 0, count: width * 4)
        for x in 0..<width {
            let (b, g, r) = colours[((x + shift) / barWidth) % colours.count]
            row[x * 4] = b
            row[x * 4 + 1] = g
            row[x * 4 + 2] = r
            row[x * 4 + 3] = 255
        }
        row.withUnsafeBytes { bytes in
            for y in 0..<height {
                (base + y * rowBytes).copyMemory(from: bytes.baseAddress!, byteCount: width * 4)
            }
        }
        return buffer
    }

    private static func audioFormat() -> CMAudioFormatDescription? {
        var description = AudioStreamBasicDescription(
            mSampleRate: sampleRate, mFormatID: kAudioFormatLinearPCM,
            mFormatFlags: kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked,
            mBytesPerPacket: 2, mFramesPerPacket: 1, mBytesPerFrame: 2, mChannelsPerFrame: 1,
            mBitsPerChannel: 16, mReserved: 0)
        var format: CMAudioFormatDescription?
        CMAudioFormatDescriptionCreate(allocator: kCFAllocatorDefault, asbd: &description, layoutSize: 0, layout: nil,
                                       magicCookieSize: 0, magicCookie: nil, extensions: nil,
                                       formatDescriptionOut: &format)
        return format
    }

    /// `count` samples of a 440 Hz tone starting at sample `start`, as 16-bit mono PCM.
    private static func toneBuffer(format: CMAudioFormatDescription, start: Int, count: Int) -> CMSampleBuffer? {
        var pcm = (0..<count).map { i -> Int16 in
            Int16(sin(2 * Double.pi * 440 * Double(start + i) / sampleRate) * 8_000)
        }
        let length = count * MemoryLayout<Int16>.size
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(allocator: kCFAllocatorDefault, memoryBlock: nil, blockLength: length,
                                                 blockAllocator: kCFAllocatorDefault, customBlockSource: nil,
                                                 offsetToData: 0, dataLength: length, flags: 0,
                                                 blockBufferOut: &block) == kCMBlockBufferNoErr,
              let block else { return nil }
        let copied = pcm.withUnsafeMutableBytes { bytes in
            CMBlockBufferReplaceDataBytes(with: bytes.baseAddress!, blockBuffer: block, offsetIntoDestination: 0,
                                          dataLength: length)
        }
        guard copied == kCMBlockBufferNoErr else { return nil }
        var buffer: CMSampleBuffer?
        let status = CMAudioSampleBufferCreateReadyWithPacketDescriptions(
            allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: format, sampleCount: count,
            presentationTimeStamp: CMTime(value: CMTimeValue(start), timescale: CMTimeScale(sampleRate)),
            packetDescriptions: nil, sampleBufferOut: &buffer)
        return status == noErr ? buffer : nil
    }
}
#endif
