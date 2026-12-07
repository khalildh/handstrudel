import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: social. Deep links, push links and the sheets they open.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    /// Link handling and the sheets a link opens.
    func socialPresentations<V: View>(_ content: V) -> some View {
        content
        .onOpenURL(perform: openSocialLink)
        .onReceive(PushManager.shared.$pendingLink.compactMap { $0 }) { url in
            PushManager.shared.pendingLink = nil
            openSocialLink(url)
        }
        .inviteRewards(auth: auth)
        .aiSongs(auth: auth, storeManager: storeManager, drafts: drafts)
        .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
            if let url = activity.webpageURL { openSocialLink(url) }
        }
        .sheet(item: $linkedChallenge) { video in
            CreatorVideoView(video: video, auth: auth, challenged: true, onTrySound: { sound in
                linkedChallenge = nil
                trySharedSound(sound)
            })
            .socialPageSheet()
        }
        .sheet(item: $linkedPerformance) { video in
            CreatorVideoView(video: video, auth: auth, onPlayAlong: { source in
                linkedPerformance = nil
                prepareBacking(source)
            }, onTrySound: { sound in
                linkedPerformance = nil
                trySharedSound(sound)
            })
            .socialPageSheet()
        }
        .sheet(item: $linkedComments) { video in
            CommentsView(video: video, auth: auth) { author in
                if author == video.userId { linkedComments = nil }
            }
            .socialFormSheet()
        }
    }

    func openSocialLink(_ url: URL) {
        if ListenPresence.shared.closeThen({ openSocialLink(url) }) { return }
        if InstrumentDocument.isInstrumentFile(url) { return openInstrumentFile(url) }
        if AISongLink.matches(url) {
            AISongCenter.shared.openFromLink()
            return
        }
        if InviteManager.shared.capture(url, signedInAndReady: auth.isSignedIn && !auth.needsProfileSetup) { return }
        guard let link = PerformanceLink(url: url) else { return }
        openPerformance(link)
    }

    func openPerformance(_ link: PerformanceLink) {
        guard SocialConfig.isConfigured else { return }
        sharedSoundLoad?.cancel()
        sharedSoundLoad = Task {
            do {
                let video = try await FeedService.video(id: link.videoID)
                guard !Task.isCancelled else { return }
                switch link {
                case .watch, .challenge:
                    if let video {
                        if link == .challenge(video.id) { linkedChallenge = video } else { linkedPerformance = video }
                    }
                    else { soundError = "This performance is no longer available." }
                case .comments:
                    if let video, video.commentsEnabled != nil { linkedComments = video }
                    else { soundError = "Comments are not available for this performance." }
                case .playAlong:
                    if let video { prepareBacking(video) }
                    else { soundError = "This backing track is no longer available." }
                case .sound:
                    if let sound = video?.soundSetup { trySharedSound(sound) }
                    else { soundError = "The creator hasn't shared a sound setup for this clip, or it is no longer available." }
                }
            } catch {
                if !Task.isCancelled { soundError = "Couldn't open this link. Check your connection and try again." }
            }
        }
    }

    #if DEBUG
    /// `--uitest-open=<route>` for the screens social owns. Returns false for a route it does not know.
    func socialUITestRoute(_ route: String) -> Bool {
        switch route {
        case "feed": destination = .feed
        case "account": destination = .account
        default: return false
        }
        return true
    }
    #endif
}
