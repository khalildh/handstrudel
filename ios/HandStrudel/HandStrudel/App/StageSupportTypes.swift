import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: stage. Types the stage uses, split out of ContentView.swift; docs/ipad-native.md, section 4.2.

enum BackingTrackVolume {
    static let defaultValue = 0.55

    static func clamped(_ value: Double) -> Double {
        value.isFinite ? min(1, max(0, value)) : defaultValue
    }
}

struct RecordingCountIn {
    let steps: Int
    let secondsPerStep: Double
    var usesBeats: Bool { steps == 4 }

    init(sourceBPM: Double?, halfSpeed: Bool) {
        if let sourceBPM, (20...400).contains(sourceBPM) {
            steps = 4
            secondsPerStep = 60 / sourceBPM * (halfSpeed ? 2 : 1)
        } else {
            steps = 3
            secondsPerStep = 1
        }
    }

    func clickTrack() -> Data? {
        guard usesBeats else { return nil }
        let sampleRate = 22_050
        let sampleCount = Int((Double(steps) * secondsPerStep * Double(sampleRate)).rounded())
        let clickLength = sampleRate / 25
        var samples = [Int16](repeating: 0, count: sampleCount)
        // One PCM buffer puts all four clicks on the same audio clock.
        for beat in 0..<steps {
            let onset = Int((Double(beat) * secondsPerStep * Double(sampleRate)).rounded())
            let frequency = beat == 0 ? 1_480.0 : 990.0
            for sample in 0..<clickLength {
                let phase = Double(sample) / Double(clickLength)
                let envelope = min(1, phase * 25) * (1 - phase) * (1 - phase)
                let wave = sin(2 * .pi * frequency * Double(sample) / Double(sampleRate))
                samples[onset + sample] = Int16(wave * envelope * 13_000).littleEndian
            }
        }

        let dataSize = sampleCount * MemoryLayout<Int16>.size
        var wav = Data(capacity: 44 + dataSize)
        func append<T: FixedWidthInteger>(_ value: T) {
            withUnsafeBytes(of: value.littleEndian) { wav.append(contentsOf: $0) }
        }
        wav.append(contentsOf: "RIFF".utf8)
        append(UInt32(36 + dataSize))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        append(UInt32(16))
        append(UInt16(1)) // Mono, signed 16-bit PCM.
        append(UInt16(1))
        append(UInt32(sampleRate))
        append(UInt32(sampleRate * 2))
        append(UInt16(2))
        append(UInt16(16))
        wav.append(contentsOf: "data".utf8)
        append(UInt32(dataSize))
        samples.withUnsafeBytes { wav.append(contentsOf: $0) }
        return wav
    }
}

@MainActor
final class BackingTrack {
    let credit: BackingCredit
    let savedBPM: Double?
    let player: AVAudioPlayer
    private let url: URL

    private init(credit: BackingCredit, savedBPM: Double?, url: URL) throws {
        self.credit = credit
        self.savedBPM = savedBPM
        self.url = url
        player = try AVAudioPlayer(contentsOf: url)
        player.numberOfLoops = -1
        player.enableRate = true
    }

    static func load(video: Video, username: String) async throws -> BackingTrack {
        let url = try await PerformanceAudio.export(video)
        do {
            return try BackingTrack(credit: BackingCredit(videoId: video.id, username: username),
                                    savedBPM: video.soundSetup?.bpm, url: url)
        } catch {
            try? FileManager.default.removeItem(at: url)
            throw error
        }
    }

    func remove() {
        player.stop()
        try? FileManager.default.removeItem(at: url)
    }
}

enum PerformanceAudio {
    static func export(_ video: Video) async throws -> URL {
        let downloaded: URL
        do {
            let (file, response) = try await URLSession.shared.download(from: video.videoURL)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
                try? FileManager.default.removeItem(at: file)
                throw SocialError.message("This clip couldn't be downloaded.")
            }
            downloaded = file
        } catch {
            if Task.isCancelled { throw CancellationError() }
            debugPrint("Performance clip download failed:", error)
            throw SocialError.message("This clip couldn't be downloaded. Try again.")
        }
        let localVideo = FileManager.default.temporaryDirectory.appendingPathComponent("Backing-\(UUID()).mp4")
        defer {
            try? FileManager.default.removeItem(at: downloaded)
            try? FileManager.default.removeItem(at: localVideo)
        }
        try Task.checkCancellation()
        try FileManager.default.moveItem(at: downloaded, to: localVideo)
        let asset = AVURLAsset(url: localVideo)
        let duration = try await asset.load(.duration).seconds
        guard duration.isFinite, (0.1...61).contains(duration),
              !(try await asset.loadTracks(withMediaType: .audio)).isEmpty,
              let exporter = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetAppleM4A)
        else { throw SocialError.message("This performance doesn't have playable backing audio.") }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("HandStrudel-\(UUID()).m4a")
        do {
            exporter.outputURL = url
            exporter.outputFileType = .m4a
            await exporter.export()
            try Task.checkCancellation()
            guard exporter.status == .completed else {
                debugPrint("Backing audio export failed:", exporter.error as Any)
                throw SocialError.message("Couldn't extract the audio from this clip.")
            }
            return url
        } catch {
            try? FileManager.default.removeItem(at: url)
            throw error
        }
    }

}

final class RecorderEvents: NSObject, RPScreenRecorderDelegate {
    var onInterruption: ((Error) -> Void)?

    func screenRecorder(_ screenRecorder: RPScreenRecorder, didStopRecordingWith previewViewController: RPPreviewViewController?, error: Error?) {
        guard let error else { return }
        DispatchQueue.main.async { [weak self] in self?.onInterruption?(error) }
    }
}

struct JamInvitation: UIViewControllerRepresentable, Identifiable {
    let id = UUID()
    let controller: GroupActivitySharingController

    func makeUIViewController(context: Context) -> GroupActivitySharingController { controller }
    func updateUIViewController(_ controller: GroupActivitySharingController, context: Context) {}
}

struct CameraRecoveryBanner: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var tracker: HandTrackingManager
    let onRetry: () -> Void
    let onTouch: () -> Void

    var body: some View {
        if let issue = tracker.cameraIssue {
            VStack(alignment: .leading, spacing: 2) {
                Text(issue.message).font(.caption)
                HStack {
                    Button("Use touch only", action: onTouch)
                        .accessibilityIdentifier("camera-recovery-touch")
                    if issue == .unavailable {
                        Button("Try camera again", action: onRetry)
                    }
                }
                .font(.caption.weight(.semibold))
                .buttonStyle(.bordered)
                .tint(palette.mediaAccent)
            }
            .foregroundStyle(.white)
            .padding(10)
            .background(.black.opacity(0.72), in: RoundedRectangle(cornerRadius: 12))
            .padding(.horizontal, 20)
        } else if tracker.isRunning && ProcessInfo.processInfo.isiOSAppOnMac {
            Button(action: tracker.rotateMacCamera) {
                Label("Rotate camera", systemImage: "rotate.right")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(.black.opacity(0.6), in: Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Turns the preview and hand tracking together")
        }
    }
}

struct JamButton: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var jam: JamSessionManager
    let action: () -> Void
    /// 44 in the top bar; 56 on the stage rail (docs/ipad-native.md, section 2.5).
    var diameter: CGFloat = 44

    var body: some View {
        Button(action: action) {
            if jam.isConnecting {
                ProgressView().tint(.white)
                    .frame(width: diameter, height: diameter)
            } else {
                Image(systemName: "shareplay")
                    .font(.system(size: diameter > 44 ? 21 : 17, weight: .semibold))
                    .foregroundStyle(jam.isActive ? palette.mediaAccent : .white)
                    .frame(width: diameter, height: diameter)
                    .background(diameter > 44 ? Color.white.opacity(0.1) : Color.black.opacity(0.55), in: Circle())
            }
        }
        .disabled(jam.isConnecting)
        .accessibilityLabel(jam.isActive ? "Leave SharePlay jam" : "Start SharePlay jam")
        .accessibilityIdentifier("shareplay-jam-button")
    }
}

struct JamStatus: View {
    @Environment(\.studioPalette) private var palette
    @ObservedObject var jam: JamSessionManager

    var body: some View {
        if jam.isActive {
            Text(jam.participantCount > 1 ? "\(jam.participantCount) people jamming" : "Waiting for friends")
                .font(.caption.weight(.semibold))
                .foregroundStyle(palette.mediaAccent)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(.black.opacity(0.65), in: Capsule())
                .allowsHitTesting(false)
        }
    }
}
