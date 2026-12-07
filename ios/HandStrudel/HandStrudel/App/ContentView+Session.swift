import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: home. Starting a session, unlocking a sound, backing tracks and opening an instrument.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    func startSession(setup: SoundSetup? = nil, useCurrentSoundAsFallback: Bool = false) {
        guard !engine.isRunning, !startingSession else { return }
        if let setup, !useCurrentSoundAsFallback, setup.isLocked(unlocked: storeManager.isUnlocked) {
            offerUnlock(for: setup)
            return
        }
        let appliedSetup = setup.map { engine.applySoundSetup($0, store: storeManager) } ?? false
        if setup != nil, !appliedSetup, !useCurrentSoundAsFallback {
            soundError = "This setup is unavailable or requires a sound pack you don't own."
            return
        }
        limitScaleToEntitlement()
        startingSession = true
        destination = .music
        if !appliedSetup { engine.switchMode(grid: false, drums: false, learn: false, scaleChordMelody: true) }
        engine.start(config: DEFAULT_MAPPING, advanced: false, input: preferredInput)
    }

    /// Shows the Pro purchase screen for a posted sound instead of a dead-end error.
    func offerUnlock(for setup: SoundSetup) {
        AppAnalytics.shared.record(.lockedSoundTapped)
        let offer = LockedSoundOffer(setup: setup)
        lastLockedSound = offer
        // Let any sheet that started this (a creator's clip, the sound sheet) finish closing first.
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 350_000_000)
            guard lastLockedSound?.id == offer.id, !engine.isRunning else { return }
            lockedSound = offer
        }
    }

    /// After the unlock screen closes, go straight into the sound if Pro is now unlocked.
    func resumeUnlockedSound() {
        guard let offer = lastLockedSound else { return }
        lastLockedSound = nil
        guard !offer.setup.isLocked(unlocked: storeManager.isUnlocked) else {
            pendingLearn = nil
            pendingReply = nil
            pendingInstrument = nil
            return
        }
        AppAnalytics.shared.record(.lockedSoundUnlocked)
        trySharedSound(offer.setup)
    }

    func limitScaleToEntitlement() {
        if let pack = engine.selectedScale.packId, !storeManager.isUnlocked(pack) {
            engine.selectedScale = .pentatonic
            engine.recomputeScaleNotes()
        }
    }

    func changePlayInput(_ input: StudioPlayInput) {
        preferredInput = input
        engine.setPlayInput(input)
    }

    /// The session opened with the post's sound is running: load its notes and teach them.
    func beginLearnToPlay(_ request: LearnToPlayRequest) {
        learnLoad?.cancel()
        learnLoad = Task {
            do {
                guard let track = try await FeedService.noteTrack(for: request.videoID) else {
                    throw SocialError.message("This performance doesn't have notes to learn.")
                }
                guard !Task.isCancelled, engine.isRunning else { return }
                let setup = request.setup
                let lanes = scaleNotes(key: setup.key, scale: setup.scale,
                                       baseOctave: engine.gridBaseOctave, octaveRange: engine.gridOctaveRange)
                guard let song = track.learnSong(title: request.title, key: setup.key, scale: setup.scale,
                                                 bpm: setup.bpm, scaleNotes: lanes) else {
                    throw SocialError.message("Couldn't turn this performance into a lesson.")
                }
                engine.switchMode(grid: false, drums: false, learn: true)
                engine.loadLearnSong(song)
            } catch {
                if !Task.isCancelled { soundError = error.localizedDescription }
            }
        }
    }

    func trySharedSound(_ setup: SoundSetup) {
        guard !engine.isRunning, !startingSession else {
            pendingLearn = nil
            pendingReply = nil
            pendingInstrument = nil
            soundError = "Close your current session, then open this sound again."
            return
        }
        startSession(setup: setup)
        // Keep a lesson or reply waiting while its sound's unlock screen is up.
        if !startingSession && !engine.isRunning && lastLockedSound == nil { pendingLearn = nil; pendingReply = nil }
    }

    func recordReviewMilestone(_ id: UUID) {
        guard !ProcessInfo.processInfo.arguments.contains("--uitesting") else { return }
        var milestones = (try? JSONDecoder().decode(CreatorReviewMilestones.self, from: reviewData)) ?? .init()
        guard milestones.record(id) else { return }
        reviewData = (try? JSONEncoder().encode(milestones)) ?? reviewData
        reviewReadyThisSession = true
    }

    func prepareBacking(_ video: Video) {
        guard !isRecording, !recorderBusy, recordCountdown == 0, activeAudioLoop == nil else {
            soundError = "Finish the current recording before starting Play Along."
            return
        }
        backingLoad?.cancel()
        backingLoad = Task {
            do {
                guard let source = try await FeedService.video(id: video.id),
                      source.backingEnabled == true else {
                    throw SocialError.message("The creator no longer allows play-along on this performance.")
                }
                guard let username = source.username, !username.isEmpty else {
                    throw SocialError.message("This performance is missing the creator credit needed for Play Along.")
                }
                let track = try await BackingTrack.load(video: source, username: username)
                guard !Task.isCancelled else { track.remove(); return }
                guard !isRecording, !recorderBusy, recordCountdown == 0, activeAudioLoop == nil else {
                    track.remove()
                    throw SocialError.message("Finish the current recording before starting Play Along.")
                }
                stopBacking()
                track.player.volume = Float(BackingTrackVolume.clamped(backingVolume))
                backing = track
                destination = .music
                if engine.isRunning {
                    playBacking(track)
                    return
                }
                backingAutoplayPending = true
                let setup = source.soundSetup.flatMap { sound in
                    sound.requiredPacks.allSatisfy { storeManager.isUnlocked($0) } ? sound : nil
                }
                startSession(setup: setup, useCurrentSoundAsFallback: true)
            } catch {
                if !Task.isCancelled {
                    debugPrint("Play Along load failed:", error)
                    soundError = (error as? SocialError)?.localizedDescription ?? "Couldn't load the backing audio. Try again."
                }
            }
        }
    }

    func stopBacking() {
        backing?.remove()
        backing = nil
        backingAutoplayPending = false
        backingPlaying = false
        showBackingMixer = false
    }

    func playBacking(_ track: BackingTrack) {
        if !isRecording && !recorderBusy && activeAudioLoop == nil { restoreInstrumentAudio() }
        backingPlaying = track.player.play()
        if !backingPlaying { soundError = "Couldn't start the backing audio. Tap Play to try again." }
    }

    /// "Play this instrument" / "Play this exactly" from a post, or Play in My instruments.
    func openInstrument(_ request: PlayInstrumentRequest) {
        showInstruments = false
        linkedPerformance = nil
        dismissAllSheets {
            guard !engine.isRunning else { return playInstrument(request) }
            pendingInstrument = request
            if let sound = request.sound { trySharedSound(sound) } else { startSession() }
        }
    }

    /// The instrument changes only the layout; the sound changes only for "Play this exactly".
    func playInstrument(_ request: PlayInstrumentRequest) {
        let sound = request.sound.flatMap { engine.applySoundSetup($0, store: storeManager) ? $0 : nil }
        if request.sound != nil && sound == nil {
            soundError = "This setup is unavailable or requires a sound pack you don't own."
        }
        engine.playInstrument(request.document, sourceVideoID: request.sourceVideoID)
        if let sound { engine.routeWheelSound(useSoundFont: sound.useSoundFont) }
    }

    /// A `.handstrudel-instrument` file opened from Files, AirDrop or Messages.
    func openInstrumentFile(_ url: URL) {
        do {
            let item = try MyInstrumentsStore.shared.importFile(at: url)
            instrumentsNotice = "Added \(item.name) to My instruments."
            Task { await MyInstrumentsStore.shared.sync() }
        } catch {
            instrumentsNotice = error.localizedDescription
        }
        guard !engine.isRunning else { return soundError = instrumentsNotice }
        destination = .music
        showInstruments = true
    }
}
