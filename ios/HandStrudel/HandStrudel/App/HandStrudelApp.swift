import SwiftUI
import AVFoundation
import RevenueCat

@main
struct HandStrudelApp: App {
    @AppStorage(StudioTheme.storageKey) private var theme: StudioTheme = .volt
    @UIApplicationDelegateAdaptor(PushAppDelegate.self) private var pushDelegate

    init() {
        #if DEBUG
        UITestState.resetIfRequested()
        #endif
        restoreInstrumentAudio()

        if StoreConfiguration.shouldConfigurePurchases {
            Purchases.logLevel = .error
            Purchases.configure(withAPIKey: StoreConfiguration.productionAPIKey)
        }

        // Crash and hang reports (MetricKit), sent only with Usage Analytics turned on.
        CrashDiagnostics.shared.start()
    }

    var body: some Scene {
        WindowGroup {
            // Frozen after the iPad foundation (docs/ipad-native.md, section 4.5). The system-overlays
            // preference that used to be here is set in ContentView, where it can depend on the screen.
            ContentView(theme: theme)
                .layoutRoot()
                .environment(\.studioPalette, theme.palette)
                .tint(theme.palette.accent)
                .onAppear {
                    UIApplication.shared.isIdleTimerDisabled = true
                }
        }
        .commands { AppCommands(router: .shared) }
    }
}

func restoreInstrumentAudio() {
    let session = AVAudioSession.sharedInstance()
    do {
        // FaceTime can hold exclusive microphone access while allowing playback.
        try session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
        try session.setActive(true)
    } catch {
        debugPrint("Instrument audio setup failed:", error)
    }
}
