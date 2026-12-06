import AVFoundation
import Foundation

/// The file an AI song is made from (docs/ai-songs.md section 3): exactly the take's audio with
/// its saved trim, half-speed takes at normal tempo, as WAV or M4A, whichever the server names.
/// It owns its temporary files and deletes them when released.
final class AISongExportedSource {
    let url: URL
    let format: AISongSourceFormat
    let bytes: Int
    let seconds: Double
    /// Keeps the draft export alive until the upload has finished; it deletes its file when released.
    private let keepAlive: AnyObject?
    private let ownsFile: Bool

    init(url: URL, format: AISongSourceFormat, bytes: Int, seconds: Double, keepAlive: AnyObject? = nil,
         ownsFile: Bool) {
        self.url = url
        self.format = format
        self.bytes = bytes
        self.seconds = seconds
        self.keepAlive = keepAlive
        self.ownsFile = ownsFile
    }

    var exists: Bool { FileManager.default.fileExists(atPath: url.path) }

    deinit {
        if ownsFile { try? FileManager.default.removeItem(at: url) }
    }
}

enum AISongSourceError: Error, Equatable {
    case noAudio
    case unreadable
    case tooManyChannels
}

/// A cancel request that work running outside the cancelled task (a detached conversion) can read.
final class AISongCancelFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false

    var isSet: Bool {
        lock.lock()
        defer { lock.unlock() }
        return value
    }

    func set() {
        lock.lock()
        value = true
        lock.unlock()
    }
}

enum AISongSourceAudio {
    /// Checks for an audio track without exporting anything (2.4 row 1).
    static func hasAudio(_ url: URL) async -> Bool {
        guard let tracks = try? await AVURLAsset(url: url).loadTracks(withMediaType: .audio) else { return false }
        return !tracks.isEmpty
    }

    /// Exports the draft's audio in `format`. Any failure of the draft export reads as
    /// "couldn't be prepared"; a missing audio track as `.noAudio`.
    @MainActor
    static func export(draft: RecordingDraft, drafts: RecordingDrafts,
                       format: AISongSourceFormat) async throws -> AISongExportedSource {
        guard await hasAudio(drafts.videoURL(for: draft.id)) else { throw AISongSourceError.noAudio }
        let export: RecordingDraftExport
        do {
            export = try await drafts.makeExport(for: draft, audioOnly: true)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw AISongSourceError.unreadable
        }
        try Task.checkCancellation()
        let m4a = export.url
        switch format {
        case .m4a:
            let seconds = try await duration(of: m4a)
            return AISongExportedSource(url: m4a, format: .m4a, bytes: try fileSize(m4a), seconds: seconds,
                                        keepAlive: export, ownsFile: false)
        case .wav:
            let wav = FileManager.default.temporaryDirectory.appending(path: "HandStrudel-ai-song-\(UUID().uuidString).wav")
            // The conversion runs detached (off the main thread), so it doesn't see this task's
            // cancellation by itself: Cancel sets the flag it checks between chunks.
            let stop = AISongCancelFlag()
            do {
                let frames = try await withTaskCancellationHandler {
                    try await Task.detached(priority: .userInitiated) {
                        try convertToWAV(source: m4a, destination: wav, isCancelled: { stop.isSet })
                    }.value
                } onCancel: {
                    stop.set()
                }
                try Task.checkCancellation()
                let seconds = frames.rate > 0 ? Double(frames.count) / frames.rate : 0
                let bytes = try fileSize(wav)
                // The M4A is no longer needed once the WAV exists.
                export.remove()
                return AISongExportedSource(url: wav, format: .wav, bytes: bytes, seconds: seconds,
                                            keepAlive: nil, ownsFile: true)
            } catch {
                // Nothing owns the WAV yet: a cancel or a failure must not leave it in tmp/.
                try? FileManager.default.removeItem(at: wav)
                throw error
            }
        }
    }

    static func duration(of url: URL) async throws -> Double {
        do {
            let seconds = try await AVURLAsset(url: url).load(.duration).seconds
            guard seconds.isFinite, seconds > 0 else { throw AISongSourceError.unreadable }
            return seconds
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw AISongSourceError.unreadable
        }
    }

    static func fileSize(_ url: URL) throws -> Int {
        guard let size = (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.intValue else {
            throw AISongSourceError.unreadable
        }
        return size
    }

    static let wavRates: Set<Double> = [44_100, 48_000]

    /// Decodes `source` (AAC in MPEG-4, or anything Core Audio reads) and writes 16-bit
    /// little-endian interleaved PCM WAV with the source's channel count, resampled to 44.1 kHz
    /// when the source rate is neither 44.1 nor 48 kHz. Returns the frames written and their rate.
    /// The writer is released before this returns, so the header is final. `isCancelled` is
    /// checked between chunks; when it answers true this throws `CancellationError` (the caller
    /// deletes the partial file).
    static func convertToWAV(source: URL, destination: URL,
                             isCancelled: () -> Bool = { false }) throws -> (count: AVAudioFramePosition, rate: Double) {
        if isCancelled() { throw CancellationError() }
        let reader: AVAudioFile
        do { reader = try AVAudioFile(forReading: source) } catch { throw AISongSourceError.unreadable }
        let input = reader.processingFormat
        let channels = input.channelCount
        guard channels >= 1 else { throw AISongSourceError.unreadable }
        guard channels <= 2 else { throw AISongSourceError.tooManyChannels }
        let outputRate = wavRates.contains(input.sampleRate) ? input.sampleRate : 44_100
        try? FileManager.default.removeItem(at: destination)
        let written = try writeWAV(reader: reader, to: destination, channels: channels, rate: outputRate,
                                   isCancelled: isCancelled)
        return (written, outputRate)
    }

    private static func writeWAV(reader: AVAudioFile, to destination: URL, channels: AVAudioChannelCount,
                                 rate: Double, isCancelled: () -> Bool) throws -> AVAudioFramePosition {
        let settings: [String: Any] = [
            AVFormatIDKey: kAudioFormatLinearPCM,
            AVSampleRateKey: rate,
            AVNumberOfChannelsKey: channels,
            AVLinearPCMBitDepthKey: 16,
            AVLinearPCMIsFloatKey: false,
            AVLinearPCMIsBigEndianKey: false,
            AVLinearPCMIsNonInterleaved: false,
        ]
        let writer: AVAudioFile
        do {
            writer = try AVAudioFile(forWriting: destination, settings: settings, commonFormat: .pcmFormatFloat32,
                                     interleaved: false)
        } catch {
            throw AISongSourceError.unreadable
        }
        let input = reader.processingFormat
        let output = writer.processingFormat
        let chunk: AVAudioFrameCount = 32_768
        var total: AVAudioFramePosition = 0
        if input.sampleRate == output.sampleRate && input.channelCount == output.channelCount {
            while reader.framePosition < reader.length {
                if isCancelled() { throw CancellationError() }
                guard let buffer = AVAudioPCMBuffer(pcmFormat: input, frameCapacity: chunk) else {
                    throw AISongSourceError.unreadable
                }
                do { try reader.read(into: buffer, frameCount: chunk) } catch { throw AISongSourceError.unreadable }
                if buffer.frameLength == 0 { break }
                do { try writer.write(from: buffer) } catch { throw AISongSourceError.unreadable }
                total += AVAudioFramePosition(buffer.frameLength)
            }
            return total
        }
        guard let converter = AVAudioConverter(from: input, to: output) else { throw AISongSourceError.unreadable }
        var finished = false
        var readError: Error?
        let ratio = output.sampleRate / input.sampleRate
        let outputCapacity = AVAudioFrameCount(Double(chunk) * ratio) + 1_024
        while true {
            if isCancelled() { throw CancellationError() }
            guard let converted = AVAudioPCMBuffer(pcmFormat: output, frameCapacity: outputCapacity) else {
                throw AISongSourceError.unreadable
            }
            var conversionError: NSError?
            let status = converter.convert(to: converted, error: &conversionError) { _, inputStatus in
                if finished {
                    inputStatus.pointee = .endOfStream
                    return nil
                }
                guard reader.framePosition < reader.length,
                      let buffer = AVAudioPCMBuffer(pcmFormat: input, frameCapacity: chunk) else {
                    finished = true
                    inputStatus.pointee = .endOfStream
                    return nil
                }
                do {
                    try reader.read(into: buffer, frameCount: chunk)
                } catch {
                    readError = error
                    finished = true
                    inputStatus.pointee = .endOfStream
                    return nil
                }
                if buffer.frameLength == 0 {
                    finished = true
                    inputStatus.pointee = .endOfStream
                    return nil
                }
                inputStatus.pointee = .haveData
                return buffer
            }
            if status == .error || conversionError != nil || readError != nil { throw AISongSourceError.unreadable }
            if converted.frameLength > 0 {
                do { try writer.write(from: converted) } catch { throw AISongSourceError.unreadable }
                total += AVAudioFramePosition(converted.frameLength)
            }
            if status == .endOfStream { break }
            if status == .inputRanDry && finished { break }
        }
        return total
    }
}
