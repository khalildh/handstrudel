import SwiftUI
import StoreKit
import ReplayKit
import GroupActivities
import Combine
import UIKit
import AVFAudio
import AVFoundation

// Owner: home. The shell: the three destinations, the bottom bar of compact width and the navigation rail of regular width.
// Split out of ContentView.swift; docs/ipad-native.md, section 4.2.

extension ContentView {
    var destinations: some View {
        VStack(spacing: 0) {
            ZStack {
                switch destination {
                case .feed:
                    if !SocialConfig.isConfigured {
                        socialUnavailable("Feed", icon: "play.rectangle")
                    } else if !feedAvailable {
                        socialUnavailable("Feed", icon: "play.rectangle",
                                          detail: "The feed is taking a short break. Your music, drafts and account still work.")
                    }
                case .music:
                    StartOverlayView(
                        status: engine.status,
                        engine: engine,
                        storeManager: storeManager,
                        starting: startingSession,
                        onStart: { startSession() },
                        onDrafts: { showDrafts = true },
                        onLoops: { showLoops = true },
                        onSetups: { showSetups = true },
                        dailyCard: SocialConfig.isConfigured ? AnyView(DailySoundCard(
                            store: .shared, auth: auth, onPlay: trySharedSound, onPlayAlong: prepareBacking,
                            onSignIn: { destination = .account })) : nil,
                        onInstruments: { showInstruments = true },
                        onAISongs: aiSongs.showsLibrary ? { AISongCenter.shared.openLibrary() } : nil,
                        keysEnabled: !homeCovered,
                        onPresentingChange: { homeUI.musicHomePresenting = $0 }
                    )
                case .account:
                    if SocialConfig.isConfigured {
                        ProfileView(auth: auth, portfolio: auth.accountPortfolio, onMakeMusic: { destination = .music },
                                    onTrySound: trySharedSound, onPlayAlong: prepareBacking)
                    } else {
                        socialUnavailable("Account", icon: "person.crop.circle")
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if (destination != .feed || !feedAvailable) && layout.isCompact { destinationTabs() }
        }
        .tint(palette.accent)
    }

    func destinationTabs(overVideo: Bool = false) -> some View {
        let ink: Color = overVideo ? .white : palette.ink
        let muted: Color = overVideo ? .white.opacity(0.78) : palette.muted
        let accent = overVideo ? palette.mediaAccent : palette.accent
        let onAccent = overVideo ? palette.mediaOnAccent : palette.onAccent
        return HStack(spacing: 0) {
            ForEach(Destination.allCases, id: \.self) { tab in
                let selected = destination == tab
                Button {
                    destination = tab
                } label: {
                    VStack(spacing: 5) {
                        Image(systemName: tab.icon)
                            .font(.system(size: 19, weight: .semibold))
                            .frame(width: 56, height: 31)
                            .background {
                                if tab == .music {
                                    Capsule().fill(selected ? accent : accent.opacity(0.16))
                                }
                            }
                            .foregroundStyle(tab == .music && selected ? onAccent
                                             : selected || tab == .music ? accent : muted)
                        Text(tab.rawValue)
                            .font(.caption2.weight(selected ? .semibold : .medium))
                            .foregroundStyle(selected ? ink : muted)
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .frame(maxWidth: .infinity, minHeight: 54)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("tab-\(tab.rawValue.lowercased())")
            }
        }
        .frame(maxWidth: 520)
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .frame(maxWidth: .infinity)
        .background {
            if overVideo {
                LinearGradient(colors: [.black.opacity(0.35), .black.opacity(0.92)], startPoint: .top, endPoint: .bottom)
                    .ignoresSafeArea(.container, edges: .bottom)
                    .allowsHitTesting(false)
            } else {
                palette.background.ignoresSafeArea(edges: .bottom)
            }
        }
        .overlay(alignment: .top) {
            if !overVideo { Rectangle().fill(palette.border).frame(height: 1).allowsHitTesting(false) }
        }
        .disabled(startingSession)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Main navigation")
        .accessibilityIdentifier("nav-bar")
    }

    func socialUnavailable(_ title: String, icon: String,
                                   detail: String = "This section is unavailable in this build.") -> some View {
        VStack(spacing: 12) {
            Label(title, systemImage: icon).font(.title2.bold())
            Text(detail).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.horizontal, 32)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("\(title.lowercased())-unavailable")
    }

    /// The content of a destination starts after the navigation rail in regular width. The feed's theater
    /// mode takes the whole window.
    var navRailInset: CGFloat {
        layout.isRegular && !feedFullscreen ? LayoutMetrics.navRailWidth : 0
    }

    /// The rail is drawn in regular width, on the same two conditions that show the bottom bar in compact.
    var showsNavRail: Bool {
        layout.isRegular && !engine.isRunning && !feedFullscreen
    }

    /// Something the shell presents covers Music home, so its plain keys and Return stay off (section 1.8).
    var homeCovered: Bool {
        HomeUIModel.shellCoversHome(onMusic: destination == .music, sessionRunning: engine.isRunning,
                                    starting: startingSession, sheetOpen: rootSheetOpen)
    }

    /// A sheet, alert or importer of the root is up.
    var rootSheetOpen: Bool {
        showDrafts || showLoops || showSetups || showInstruments || lockedSound != nil || reviewingDraft != nil
            || homeUI.showStore || homeUI.showInstrumentImporter || soundError != nil || linkedComments != nil
            || linkedPerformance != nil || linkedChallenge != nil || jamInvitation != nil
            || aiSongs.libraryPresented || aiSongs.linkAlert != nil
    }

    /// The notice shown after a draft's post finished or failed while its sheet was closed. In regular width
    /// it sits at the top centre of the content area, at most 420 pt wide.
    @ViewBuilder
    var draftNoticeOverlay: some View {
        if let draftPostNotice {
            Text(draftPostNotice)
                .font(.subheadline.weight(.semibold))
                .multilineTextAlignment(.center)
                .foregroundStyle(palette.ink)
                .padding(12)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                .frame(maxWidth: layout.isRegular ? 420 : nil)
                .padding(.horizontal, 16)
                .padding(.top, layout.isRegular ? 16 : 54)
                .padding(.leading, navRailInset)
                .allowsHitTesting(false)
                .accessibilityIdentifier("draft-post-notice")
        }
    }

    /// The menu items and Command keys that belong to the shell: the three destinations.
    func shellCommands<V: View>(_ content: V) -> some View {
        content
            .onAppCommand(.showFeed) { destination = .feed }
            .onAppCommand(.showMusic) { destination = .music }
            .onAppCommand(.showAccount) { destination = .account }
            .onAppear { updateShellCommands() }
            .onChange(of: engine.isRunning) { _ in updateShellCommands() }
            .onChange(of: startingSession) { _ in updateShellCommands() }
    }

    func updateShellCommands() {
        let free = !engine.isRunning && !startingSession
        AppCommandRouter.shared.setEnabled(free ? [.showFeed, .showMusic, .showAccount] : [], for: .shell)
    }
}

/// The navigation of regular width: the three destinations on the leading edge. Stateless, and drawn as an
/// overlay, so showing or hiding it rebuilds nothing else. The identifiers and the label are the bottom bar's,
/// so one UI test works in both widths.
struct NavRail: View {
    @Binding var selection: ContentView.Destination
    var disabled = false
    @Environment(\.studioPalette) private var palette

    var body: some View {
        VStack(spacing: 8) {
            ForEach(ContentView.Destination.allCases, id: \.self) { tab in
                let selected = selection == tab
                Button {
                    selection = tab
                } label: {
                    VStack(spacing: 4) {
                        Image(systemName: tab.icon)
                            .font(.system(size: 22, weight: .semibold))
                        Text(tab.rawValue)
                            .font(.system(size: 11, weight: selected ? .semibold : .medium))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .foregroundStyle(selected ? palette.accent : palette.muted)
                    .frame(width: 64, height: 64)
                    .background {
                        if selected {
                            RoundedRectangle(cornerRadius: 18, style: .continuous).fill(palette.accent.opacity(0.18))
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .hoverHighlight(RoundedRectangle(cornerRadius: 18, style: .continuous))
                .accessibilityAddTraits(selected ? .isSelected : [])
                .accessibilityIdentifier("tab-\(tab.rawValue.lowercased())")
            }
            Spacer(minLength: 0)
        }
        // Clear of the iPadOS window controls.
        .padding(.top, LayoutMetrics.windowControlsClearance)
        .frame(width: LayoutMetrics.navRailWidth)
        .frame(maxHeight: .infinity)
        .background { palette.background.ignoresSafeArea() }
        .overlay(alignment: .trailing) {
            Rectangle().fill(palette.border).frame(width: 1).ignoresSafeArea().allowsHitTesting(false)
        }
        .disabled(disabled)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Main navigation")
        .accessibilityIdentifier("nav-rail")
    }
}
