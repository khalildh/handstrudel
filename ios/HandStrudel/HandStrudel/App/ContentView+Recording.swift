import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: stage. Recording a take and an audio loop.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    // MARK: - Recording

    func toggleAudioLoop() {
        if activeAudioLoop != nil { finishAudioLoop(); return }
        guard engine.isRunning, !isRecording, !recorderBusy, recordCountdown == 0 else { return }
        guard engine.savedLoops.count < EngineController.maxLoops else {
            showLoopNotice("Delete a saved loop before recording another.")
            return
        }
        let recorder = RPScreenRecorder.shared()
        guard recorder.isAvailable else {
            recordingError = "Audio capture isn't available right now."
            return
        }
        let capture = CapturedLoopFile()
        activeAudioLoop = capture
        engine.loopCaptureBusy = true
        recorder.isMicrophoneEnabled = false
        let bpm = engine.manualBPM
        let duration = min(90, max(1, engine.loopRecorder.loopDuration(bpm: bpm)))
        recorder.startCapture(handler: { sample, type, error in
            if let error { capture.fail(error) }
            if type == .audioApp { capture.append(sample) }
        }, completionHandler: { error in
            DispatchQueue.main.async {
                guard activeAudioLoop?.id == capture.id else { return }
                engine.loopCaptureBusy = false
                if let error {
                    capture.discard()
                    activeAudioLoop = nil
                    recordingError = "Couldn't start loop recording. \(error.localizedDescription)"
                    return
                }
                engine.isLoopRecording = true
                if scenePhase == .background { finishAudioLoop(); return }
                showLoopNotice("Recording app audio. Tap again to stop.")
                loopCaptureTask = Task {
                    let start = Date()
                    while !Task.isCancelled {
                        let elapsed = Date().timeIntervalSince(start)
                        engine.loopRecordingProgress = min(1, elapsed / duration)
                        if elapsed >= duration { finishAudioLoop(); return }
                        try? await Task.sleep(nanoseconds: 100_000_000)
                    }
                }
            }
        })
    }

    func finishAudioLoop() {
        guard let capture = activeAudioLoop, !engine.loopCaptureBusy else { return }
        engine.loopCaptureBusy = true
        loopCaptureTask?.cancel()
        loopCaptureTask = nil
        RPScreenRecorder.shared().stopCapture { error in
            DispatchQueue.main.async {
                resolveAudioLoop(capture, interruption: error)
            }
        }
    }

    func resolveAudioLoop(_ capture: CapturedLoopFile, interruption: Error?) {
        guard activeAudioLoop?.id == capture.id else { return }
        loopCaptureTask?.cancel()
        loopCaptureTask = nil
        activeAudioLoop = nil
        engine.loopCaptureBusy = false
        engine.isLoopRecording = false
        engine.loopRecordingProgress = 0
        restoreInstrumentAudio()
        do {
            let duration = try capture.finish()
            let autoplay = scenePhase == .active && interruption == nil
            let started = engine.saveCapturedLoop(id: capture.id, duration: duration, bpm: engine.manualBPM,
                                                   mode: engine.currentModeString, autoplay: autoplay)
            if interruption != nil {
                showLoopNotice("Recording interrupted. Partial loop saved as WAV.")
            } else if autoplay && !started {
                recordingError = "The loop was saved, but it couldn't start playing. Try it from the loop shelf."
            } else {
                showLoopNotice("Loop saved as WAV.")
            }
        } catch {
            capture.discard()
            recordingError = "Couldn't save the loop. \((interruption ?? error).localizedDescription)"
        }
    }

    func showLoopNotice(_ message: String) {
        loopMessage = message
        withAnimation { showLoopSaved = true }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) {
            if loopMessage == message { withAnimation { showLoopSaved = false } }
        }
    }

    /// `--uitest-fake-recorder` (DEBUG): the take runs as usual, but the clip is written by `TakeFixture`
    /// instead of ReplayKit, which does not record in the simulator (docs/ipad-native.md, section 4.6).
    var usesFakeRecorder: Bool {
        #if DEBUG
        return ProcessInfo.processInfo.arguments.contains("--uitest-fake-recorder")
        #else
        return false
        #endif
    }

    /// The stage changed size: a countdown is cancelled and a take is stopped and kept as a draft, because
    /// its take region no longer matches the window (section 2.7, item 7).
    func stageSizeChanged(_ size: CGSize) {
        guard let start = stageUI.sizeAtTakeStart,
              TakeFramer.shouldEndTake(sizeAtStart: start, sizeNow: size) else { return }
        if recordCountdown > 0 {
            cancelCountdown()
        } else if isRecording, !recorderBusy {
            stageUI.sizeAtTakeStart = nil
            stageUI.takeEndedByResize = true
            stopRecording()
        }
    }

    func startRecordingCountdown() {
        let recorder = RPScreenRecorder.shared()
        guard engine.isRunning, !isRecording, !recorderBusy, activeAudioLoop == nil, recordCountdown == 0 else { return }
        guard !recordAtHalfSpeed || engine.supportsHalfSpeedRecording else {
            recordingError = "Half speed is available in solo play. End the jam, guided lesson, or saved sequence first."
            return
        }
        guard recorder.isAvailable || usesFakeRecorder else {
            recordingError = "Screen recording isn’t available right now."
            return
        }
        let countIn = RecordingCountIn(sourceBPM: backing?.savedBPM, halfSpeed: recordAtHalfSpeed)
        backing?.player.pause()
        backingPlaying = false
        showBackingMixer = false
        countingBeats = countIn.usesBeats
        recordCountdown = countIn.steps
        countInClick = countIn.clickTrack().flatMap { try? AVAudioPlayer(data: $0) }
        countInClick?.prepareToPlay()
        stageUI.sizeAtTakeStart = stage.container
        captureTask = Task {
            guard !Task.isCancelled else { return }
            let clock = ContinuousClock()
            let start = clock.now
            countInClick?.play()
            for elapsedSteps in 1...countIn.steps {
                try? await clock.sleep(until: start.advanced(by: .seconds(Double(elapsedSteps) * countIn.secondsPerStep)))
                guard !Task.isCancelled else { return }
                recordCountdown = countIn.steps - elapsedSteps
            }
            clearCountdown()
            if engine.isRunning, scenePhase != .background { startRecording() } else { stageUI.sizeAtTakeStart = nil }
        }
    }

    func cancelCountdown() {
        guard recordCountdown > 0 else { return }
        captureTask?.cancel()
        clearCountdown()
        stageUI.sizeAtTakeStart = nil
    }

    func clearCountdown() {
        countInClick?.stop()
        countInClick = nil
        captureTask = nil
        recordCountdown = 0
        countingBeats = false
    }

    func startRecording() {
        let recorder = RPScreenRecorder.shared()
        guard !recordAtHalfSpeed || engine.supportsHalfSpeedRecording else {
            recordingError = "Half-speed recording is unavailable in this session."
            return
        }
        // The take region and how it becomes a portrait video (section 2.7). On iPhone the region is the whole
        // window and the plan is `.none`: nothing is stored and the file is left alone, as before.
        let window = stageUI.window ?? UIApplication.shared.connectedScenes
            .compactMap({ $0 as? UIWindowScene }).first?.windows.first
        let region = takeRegion
        let plan = TakeFramer.plan(region: region, window: window?.bounds.size ?? stage.container)
        var pending: PendingReframe?
        if plan != .none, let window {
            let screen = window.windowScene?.screen ?? UIScreen.main
            pending = PendingReframe(region: region, windowSize: window.bounds.size,
                                     windowFrameInScreen: window.convert(window.bounds, to: screen.coordinateSpace),
                                     screenSize: screen.bounds.size, displayScale: screen.scale)
        }
        let draft: RecordingDraft
        do {
            let sound = engine.currentSoundSetup
            draft = try drafts.begin(instrument: sound?.instrumentName, mode: currentModeName, soundSetup: sound,
                                     backingCredit: backing?.credit, replyTo: replyTarget, halfSpeed: recordAtHalfSpeed,
                                     playedInstrument: engine.instrumentForPosting, pendingReframe: pending)
        } catch {
            recordingError = "Couldn’t create a private draft. \(error.localizedDescription)"
            return
        }
        activeDraft = draft
        recorderBusy = true
        engine.setRecordingTempo(halfSpeed: draft.recordedAtHalfSpeed == true)
        backing?.player.rate = Float(engine.recordingTempoScale)
        backing?.player.pause()
        backingPlaying = false

        recordingUsesMicrophone = false
        if recordPerformanceMicrophone, !engine.jamSession.isActive, !engine.jamSession.canActivate {
            let audio = AVAudioSession.sharedInstance()
            do {
                try audio.setCategory(.playAndRecord, mode: .default, options: [.mixWithOthers, .defaultToSpeaker])
                try audio.setActive(true)
                recordingUsesMicrophone = true
            } catch {
                restoreInstrumentAudio()
            }
        }
        recorder.isMicrophoneEnabled = recordingUsesMicrophone
        if var take = activeDraft {
            take.includesMicrophone = recordingUsesMicrophone
            take.recordedInJam = engine.jamSession.isActive
            activeDraft = take
            try? drafts.recordCaptureContext(take)
        }

        // Add watermark overlay for branding in recording: in the stage's own window, inside the take region,
        // scaled so it is the same share of the finished video as on an iPhone. On iPhone: the window's bounds
        // at scale 1, as before.
        if let window {
            let wm = WatermarkManager.createWatermarkView(
                frame: plan == .none ? window.bounds : region, credit: draft.backingCredit,
                scale: TakeFramer.watermarkScale(plan: plan, region: region))
            window.addSubview(wm)
            watermarkView = wm
        }

        let started: (Error?) -> Void = { error in
            if let error {
                drafts.discardUnfinished(draft)
                finishRecordingUI()
                recordingError = "Couldn’t start recording. \(error.localizedDescription)"
            } else {
                recorderBusy = false
                isRecording = true
                engine.noteCapture.start()
                AppAnalytics.shared.record(.recordingStarted)
                if scenePhase == .background { stopRecording(); return }
                if draft.recordedAtHalfSpeed == true && !engine.supportsHalfSpeedRecording {
                    stopRecording()
                    return
                }
                if let backing {
                    backing.player.currentTime = 0
                    backingPlaying = backing.player.play()
                    if !backingPlaying {
                        recordingError = "The backing track couldn't start. Check the take before sharing."
                        stopRecording()
                        return
                    }
                }
                captureTask = Task {
                    let captureLimit = Double(RecordingDrafts.recordingLimit) / draft.outputScale
                    try? await Task.sleep(nanoseconds: UInt64(captureLimit * 1_000_000_000))
                    if !Task.isCancelled { stopRecording() }
                }
            }
        }
        if usesFakeRecorder {
            DispatchQueue.main.async { started(nil) }
        } else {
            recorder.startRecording { error in
                DispatchQueue.main.async { started(error) }
            }
        }
    }

    func stopRecording() {
        guard isRecording, !recorderBusy, var take = activeDraft else { return }
        recorderBusy = true
        let notes = engine.noteCapture.stop()
        take.capturedNotes = notes.isEmpty ? nil : notes
        let draft = take
        captureTask?.cancel()
        engine.setRecordingTempo(halfSpeed: false)
        let recorder = RPScreenRecorder.shared()
        let outputURL = drafts.videoURL(for: draft.id)

        let stopped: (Error?) -> Void = { error in
            let endedByResize = stageUI.takeEndedByResize
            stageUI.takeEndedByResize = false
            finishRecordingUI()
            do {
                if let error { throw error }
                try completeLiveRecording(draft)
                if endedByResize {
                    recordingError = "Recording stopped because the window changed. Your take was saved."
                } else if scenePhase != .background {
                    reviewingDraft = draft
                }
            } catch {
                if (try? completeLiveRecording(draft)) != nil {
                    recordingError = "Recording was interrupted. Check Private drafts for the saved take."
                } else {
                    drafts.discardUnfinished(draft)
                    recordingError = "Couldn’t save this take. \(error.localizedDescription)"
                }
            }
        }
        #if DEBUG
        if usesFakeRecorder {
            // The clip ReplayKit would give for this window: its points times the display scale.
            let window = watermarkView?.window ?? stageUI.window
            let points = window?.bounds.size ?? stage.container
            let scale = window?.windowScene?.screen.scale ?? 2
            let pixels = CGSize(width: points.width * scale, height: points.height * scale)
            Task { @MainActor in
                do {
                    try await TakeFixture.write(to: outputURL, pixelSize: pixels, duration: 2)
                    stopped(nil)
                } catch {
                    stopped(error)
                }
            }
            return
        }
        #endif
        recorder.stopRecording(withOutput: outputURL) { error in
            DispatchQueue.main.async { stopped(error) }
        }
    }

    func completeLiveRecording(_ draft: RecordingDraft) throws {
        try drafts.complete(draft)
        AppAnalytics.shared.record(.recordingSaved)
        // An iPad take becomes a portrait video in the background; the review opens at once (section 2.7).
        drafts.reframeIfNeeded(draft.id)
    }

    func finishRecordingUI() {
        captureTask?.cancel()
        backing?.player.pause()
        backing?.player.rate = 1
        engine.setRecordingTempo(halfSpeed: false)
        backingPlaying = false
        if recordingUsesMicrophone {
            RPScreenRecorder.shared().isMicrophoneEnabled = false
            restoreInstrumentAudio()
            recordingUsesMicrophone = false
        }
        isRecording = false
        recorderBusy = false
        _ = engine.noteCapture.stop()
        captureTask = nil
        activeDraft = nil
        stageUI.sizeAtTakeStart = nil
        watermarkView?.removeFromSuperview()
        watermarkView = nil
    }
}
