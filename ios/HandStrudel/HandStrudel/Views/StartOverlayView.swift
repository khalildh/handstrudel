import SwiftUI

struct StudioActionStyle: ButtonStyle {
    @Environment(\.studioPalette) private var palette
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .frame(maxWidth: .infinity, minHeight: 54)
            .padding(.horizontal, 18)
            .foregroundStyle(palette.onAccent)
            .background(palette.accent, in: RoundedRectangle(cornerRadius: 17))
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
    }
}

struct StudioInputPicker: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.openURL) private var openURL
    @Binding var selection: StudioPlayInput
    @ObservedObject var tracker: HandTrackingManager

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Picker("Play input", selection: $selection) {
                ForEach(StudioPlayInput.allCases) { input in
                    Text(input.label).tag(input)
                }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("studio-play-input")
            Text(selection == .air ? "Use gestures or tap. Gestures use the front camera." : "Play the wheel by touch. The camera stays off.")
                .font(.caption)
                .foregroundStyle(palette.muted)
            if tracker.cameraIssue == .permissionDenied {
                Button("Open Camera Settings") {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }
                .font(.caption.weight(.semibold))
            }
        }
    }
}

struct StartOverlayView: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.layoutContext) private var layout
    let status: String
    @ObservedObject var engine: EngineController
    @ObservedObject var storeManager: StoreManager
    let starting: Bool
    let onStart: () -> Void
    let onDrafts: () -> Void
    let onLoops: () -> Void
    let onSetups: () -> Void
    /// "Today's sound", shown under the title when social features are available.
    var dailyCard: AnyView? = nil
    var onInstruments: (() -> Void)? = nil
    /// Opens the AI song library; nil (no shortcut at all) unless the library rule of
    /// docs/ai-songs.md 2.2 holds.
    var onAISongs: (() -> Void)? = nil
    /// False while the shell has a sheet of its own over Music home, so the arrow keys and Return
    /// (section 1.8) do nothing behind it.
    var keysEnabled = true
    /// Told whether Music home has a sheet or popover of its own up, so the root's menu commands wait for it.
    var onPresentingChange: ((Bool) -> Void)? = nil

    @State private var showSounds = false
    @State private var showAppearance = false
    @State private var showInstrumentSheet = false
    @State private var showProgressionSheet = false
    @State private var showScaleSheet = false
    /// The paywall a picker popover asked for (regular width), presented from the root once the popover has
    /// closed, so it can be a page sheet. `rootPaywallPending` covers the moment in between.
    @State private var showRootPaywall = false
    @State private var rootPaywallPending = false
    /// Where Music home's rows and title were laid out when the open picker or the appearance popover opened.
    /// It shows only while that arrangement is still on screen: the views it was anchored to are replaced when
    /// the window changes width, and presenting it again from the new ones while the old one is dismissed
    /// crashed the app.
    @State private var popoverHost: SoundRowsHost? = nil
    @State private var preview: Task<Void, Never>?
    @State private var isPreviewing = false
    @State private var previewFailed = false
    /// Counts taps that ask regular width to bring the inline sound settings into view.
    @State private var revealSoundPanel = 0
    /// The inline sound settings are outlined for a moment after "Change sound" brought them into view.
    @State private var soundPanelHighlighted = false
    @ScaledMetric(relativeTo: .largeTitle) private var headlineSize = 51.0

    /// Music home's columns for the space it has: the window minus the navigation rail in regular width.
    private var columns: HomeColumns {
        let rail = layout.isRegular ? LayoutMetrics.navRailWidth : 0
        return HomeColumns.make(contentWidth: layout.size.width - rail, mode: layout.mode,
                                contentHeight: layout.size.height)
    }

    /// A sheet or popover of Music home's own is open.
    private var ownPresentationOpen: Bool {
        showSounds || showAppearance || showInstrumentSheet || showProgressionSheet || showScaleSheet
            || showRootPaywall || rootPaywallPending
    }

    /// A picker popover's Pro row was tapped: close the popover, then present the paywall from the root.
    private func paywallFromPopover(_ flag: Binding<Bool>) {
        rootPaywallPending = true
        flag.wrappedValue = false
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
            rootPaywallPending = false
            showRootPaywall = true
        }
    }

    /// No sheet or popover of Music home's own is open, and the shell has none either.
    private var nothingCovers: Bool {
        HomeUIModel.homeKeysActive(shellCovers: !keysEnabled, starting: starting,
                                   homePresentationOpen: ownPresentationOpen)
    }

    /// Where the sound settings rows live: the sheet (compact), under the carousel (one regular column) or
    /// in the trailing column (wide). A picker popover belongs to the rows it opened from.
    enum SoundRowsHost { case sheet, column, trailing }

    private var soundRowsHost: SoundRowsHost {
        columns.isCompact ? .sheet : (columns.isTwoColumns ? .trailing : .column)
    }

    /// Under the carousel the rows sit in the lower half of the window: a picker opens above its row, where
    /// it has the height it needs (below it, its navigation bar was pushed out of the popover).
    private var pickerArrowEdge: Edge {
        soundRowsHost == .column ? .bottom : .top
    }

    private func openPicker(_ flag: Binding<Bool>) {
        popoverHost = soundRowsHost
        flag.wrappedValue = true
    }

    /// A picker's (or the appearance popover's) flag, shown only from the views it was opened from.
    private func pickerPresented(_ flag: Binding<Bool>) -> Binding<Bool> {
        Binding(get: { flag.wrappedValue && popoverHost == soundRowsHost },
                set: { flag.wrappedValue = $0 })
    }

    /// The same, limited to one place a picker is attached: on its row inside the sound sheet (compact), or
    /// over the inline row from Music home's root (regular width). Presented from the root, a popover does not
    /// inherit the page's `foregroundStyle(palette.ink)`, which turns toolbar buttons white and hides their
    /// disabled state.
    private func pickerPresented(_ flag: Binding<Bool>, inSheet: Bool) -> Binding<Bool> {
        Binding(get: { flag.wrappedValue && popoverHost == soundRowsHost && (soundRowsHost == .sheet) == inSheet },
                set: { flag.wrappedValue = $0 })
    }

    /// The controls Music home's root-attached presentations point at.
    private enum HomeAnchor: Hashable { case appearance, instrument, progression, scale }

    var body: some View {
        homeLayout
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
        // Attached outside the page's foreground style, as the appearance sheet of 1.0.3 was, so the screens
        // they present draw their own accent buttons (iPhone: Done in lime, exactly as before).
        .anchoredPresentation(to: HomeAnchor.appearance) { anchor in
            anchor.adaptivePopover(isPresented: pickerPresented($showAppearance), size: LayoutMetrics.smallPopover) {
                StudioThemePicker()
            }
        }
        .anchoredPresentation(to: HomeAnchor.instrument) { anchor in
            anchor.adaptivePopover(isPresented: pickerPresented($showInstrumentSheet, inSheet: false),
                                   size: LayoutMetrics.pickerPopover, arrowEdge: pickerArrowEdge) {
                instrumentPicker
                    .environment(\.pickerPaywall, { paywallFromPopover($showInstrumentSheet) })
            }
        }
        .anchoredPresentation(to: HomeAnchor.progression) { anchor in
            anchor.adaptivePopover(isPresented: pickerPresented($showProgressionSheet, inSheet: false),
                                   size: LayoutMetrics.pickerPopover, arrowEdge: pickerArrowEdge) {
                progressionPicker
                    .environment(\.pickerPaywall, { paywallFromPopover($showProgressionSheet) })
            }
        }
        .anchoredPresentation(to: HomeAnchor.scale) { anchor in
            anchor.adaptivePopover(isPresented: pickerPresented($showScaleSheet, inSheet: false),
                                   size: LayoutMetrics.pickerPopover, arrowEdge: pickerArrowEdge) {
                scalePicker
                    .environment(\.pickerPaywall, { paywallFromPopover($showScaleSheet) })
            }
        }
        .sheet(isPresented: $showRootPaywall) {
            proPaywall(storeManager: storeManager)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                .regularSheetSizing(.page, when: layout.isRegular)
        }
        .onChange(of: scenePhase) { if $0 != .active { stopPreview() } }
        .onChange(of: starting) { if $0 { stopPreview() } }
        .onDisappear {
            stopPreview()
            onPresentingChange?(false)
        }
        .sheet(isPresented: $showSounds) {
            soundsSheet
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
                .regularSheetSizing(when: layout.isRegular)
        }
        .onChange(of: soundRowsHost) { _ in
            // The rows a picker opened from, and the title the appearance popover opened from, have been
            // replaced (and in regular width the settings are inline, so the sheet would show them a second
            // time): close the sheet and every popover, or their flags would stay set with nothing on screen
            // and keep the keys and the menu commands off.
            showSounds = false
            showAppearance = false
            showInstrumentSheet = false
            showScaleSheet = false
            showProgressionSheet = false
        }
        .onChange(of: ownPresentationOpen) { onPresentingChange?($0) }
        .onAppear { onPresentingChange?(ownPresentationOpen) }
        // Left and right arrows turn the carousel (section 1.8, plain-key rule).
        .plainKey(.leftArrow, enabled: nothingCovers) { stepInstrument(-1) }
        .plainKey(.rightArrow, enabled: nothingCovers) { stepInstrument(1) }
        .task {
            if storeManager.products.isEmpty {
                await storeManager.loadProducts()
            }
        }
    }

    /// One arrangement per width. Compact is exactly the phone layout. Crossing 1000 pt rearranges the
    /// columns and may lose the scroll offset (section 1.5); the state of this view is kept.
    @ViewBuilder
    private var homeLayout: some View {
        if let leading = columns.leading, let trailing = columns.trailing {
            wideLayout(leading: leading, trailing: trailing)
        } else {
            VStack(spacing: 0) {
                studioContent
                startColumn
            }
        }
    }

    private var startColumn: some View {
        VStack(alignment: .leading, spacing: 8) {
            if status.hasPrefix("error:") {
                Text(status).font(.footnote).foregroundStyle(.orange)
            }
            startButton
        }
        // Regular width: as wide as the hero card above it. Compact: the phone's 520 pt column.
        .padding(.horizontal, columns.isCompact ? 22 : (columns.isTwoColumns ? 0 : HomeColumns.regularGutter))
        .padding(.vertical, 12)
        .frame(maxWidth: startColumnWidth)
        .frame(maxWidth: .infinity)
        .layoutPriority(1)
    }

    private var startColumnWidth: CGFloat {
        guard let leading = columns.leading else { return 520 }
        return columns.isTwoColumns ? leading : leading + 2 * HomeColumns.regularGutter
    }

    /// Compact: exactly the phone's column. Regular: the same column 640 pt wide, with the sound settings
    /// and the library tiles under the carousel instead of the "Change sound" sheet and the text links.
    private var studioContent: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    title
                    if let dailyCard { dailyCard }
                    heroCard
                    if columns.isCompact {
                        libraryShortcuts
                    } else {
                        inlineSoundPanel
                            .id(Self.soundPanelID)
                        libraryTiles
                    }
                }
                .padding(.horizontal, columns.isCompact ? 22 : HomeColumns.regularGutter)
                .padding(.top, 18)
                .padding(.bottom, 12)
                .frame(maxWidth: columns.leading.map { $0 + 2 * HomeColumns.regularGutter } ?? 520)
                .frame(maxWidth: .infinity)
            }
            .scrollIndicators(.hidden)
            .onChange(of: revealSoundPanel) { _ in
                guard !columns.isCompact else { return }
                withAnimation(.easeInOut(duration: 0.3)) { proxy.scrollTo(Self.soundPanelID, anchor: .center) }
            }
        }
    }

    /// Regular width, 1000 pt and wider: the instrument and Start on the leading side; today's sound, the
    /// sound settings (the content of the "Change sound" sheet) and the library on the trailing side.
    private func wideLayout(leading: CGFloat, trailing: CGFloat) -> some View {
        HStack(alignment: .top, spacing: HomeColumns.gap) {
            VStack(spacing: 0) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        title
                        heroCard
                    }
                    .padding(.top, 18)
                    .padding(.bottom, 12)
                }
                .scrollIndicators(.hidden)
                startColumn
            }
            // Flexible, never fixed: a fixed width would make the content wider than a window that has just
            // turned to portrait, and the measured window size would follow it (the layout root measures the
            // content).
            .frame(minWidth: 0, maxWidth: leading)
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 20) {
                        if let dailyCard { dailyCard }
                        inlineSoundPanel
                            .id(Self.soundPanelID)
                        libraryTiles
                    }
                    // Level with the title row of the leading column.
                    .padding(.top, 18)
                    .padding(.bottom, 24)
                }
                .scrollIndicators(.hidden)
                .onChange(of: revealSoundPanel) { _ in
                    withAnimation(.easeInOut(duration: 0.3)) { proxy.scrollTo(Self.soundPanelID, anchor: .top) }
                }
            }
            .frame(minWidth: 0, maxWidth: trailing)
        }
        .padding(.horizontal, HomeColumns.wideGutter)
        .frame(minWidth: 0, maxWidth: .infinity)
    }

    private static let soundPanelID = "home-sound-panel"

    /// The settings of the "Change sound" sheet, laid out in the trailing column.
    private var inlineSoundPanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label("SOUND SETUP", systemImage: "slider.horizontal.3")
                .font(.caption2.monospaced().weight(.semibold))
                .tracking(1.6)
                .foregroundStyle(palette.accent)
                .accessibilityAddTraits(.isHeader)
            soundSettingsRows
                .overlay {
                    // "Change sound" in regular width: the panel is already on screen, so show where it is.
                    RoundedRectangle(cornerRadius: 21)
                        .strokeBorder(palette.accent, lineWidth: 2)
                        .opacity(soundPanelHighlighted ? 1 : 0)
                        .allowsHitTesting(false)
                }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("home-sound-panel")
        .onChange(of: revealSoundPanel) { _ in
            withAnimation(.easeOut(duration: 0.2)) { soundPanelHighlighted = true }
            Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(1100))
                withAnimation(.easeOut(duration: 0.5)) { soundPanelHighlighted = false }
            }
        }
    }

    private struct LibraryItem: Identifiable {
        let id: String
        let title: LocalizedStringKey
        let icon: String
        let action: () -> Void
    }

    private var libraryItems: [LibraryItem] {
        var items = [
            LibraryItem(id: "private-drafts-button", title: "Private drafts", icon: "film.stack", action: onDrafts),
            LibraryItem(id: "music-presets-button", title: "Presets", icon: "square.stack", action: onSetups),
            LibraryItem(id: "music-loop-shelf", title: "Loops", icon: "repeat", action: onLoops),
        ]
        if let onInstruments {
            items.append(LibraryItem(id: "my-instruments-button", title: "Instruments", icon: "circle.circle",
                                     action: onInstruments))
        }
        if let onAISongs {
            items.append(LibraryItem(id: "music-ai-songs", title: "AI songs", icon: "wand.and.stars", action: onAISongs))
        }
        return items
    }

    /// The library as tiles: 2 x 2 in the trailing column, one row of four under the carousel, one per row
    /// in the trailing column at the larger accessibility text sizes. The tiles of a row share one height.
    private var libraryTiles: some View {
        let width = columns.trailing ?? columns.leading ?? LayoutMetrics.homeTrailingColumn
        let items = libraryItems
        let fit = HomeColumns.libraryTilesPerRow(columnWidth: width,
                                                 accessibilityText: dynamicTypeSize.isAccessibilitySize)
        // Five tiles (with AI songs) read better as three over two than as four over one.
        let perRow = items.count == 5 && fit == 4 ? 3 : fit
        let rows: [[LibraryItem]] = stride(from: 0, to: items.count, by: perRow).map { start in
            Array(items[start..<min(start + perRow, items.count)])
        }
        return VStack(spacing: 10) {
            ForEach(rows.indices, id: \.self) { index in
                HStack(alignment: .top, spacing: 10) {
                    ForEach(rows[index]) { item in
                        libraryTile(item.title, icon: item.icon, action: item.action)
                            .accessibilityIdentifier(item.id)
                    }
                    // Keeps the tiles of a short last row as wide as the others.
                    ForEach(0..<(perRow - rows[index].count), id: \.self) { _ in
                        Color.clear.frame(maxWidth: .infinity, maxHeight: 1)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func libraryTile(_ title: LocalizedStringKey, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 8) {
                Image(systemName: icon)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(palette.accent)
                    // One height for every symbol, so the titles of a row line up.
                    .frame(height: 24, alignment: .leading)
                    .accessibilityHidden(true)
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(palette.ink)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .padding(14)
            .frame(maxWidth: .infinity, minHeight: 72, maxHeight: .infinity, alignment: .topLeading)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 16))
            .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(palette.border).allowsHitTesting(false) }
            .contentShape(RoundedRectangle(cornerRadius: 16))
        }
        .buttonStyle(.plain)
        .hoverLift()
    }

    @ViewBuilder private var libraryShortcuts: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                // One column at accessibility sizes, however many shortcuts there are.
                VStack(spacing: 8) {
                    draftsShortcut
                    presetsShortcut
                    loopsShortcut
                    if let onInstruments { instrumentsShortcut(onInstruments) }
                    if let onAISongs { aiSongsShortcut(onAISongs) }
                }
            } else if let onAISongs {
                if let onInstruments {
                    // Five shortcuts: three over two.
                    VStack(spacing: 8) {
                        HStack(spacing: 8) {
                            draftsShortcut
                            presetsShortcut
                            loopsShortcut
                        }
                        HStack(spacing: 8) {
                            instrumentsShortcut(onInstruments)
                            aiSongsShortcut(onAISongs)
                        }
                    }
                } else {
                    // Four shortcuts: a 2 x 2 grid.
                    Grid(horizontalSpacing: 8, verticalSpacing: 8) {
                        GridRow {
                            draftsShortcut
                            presetsShortcut
                        }
                        GridRow {
                            loopsShortcut
                            aiSongsShortcut(onAISongs)
                        }
                    }
                }
            } else {
                HStack(spacing: 8) {
                    draftsShortcut
                    presetsShortcut
                    loopsShortcut
                    if let onInstruments { instrumentsShortcut(onInstruments) }
                }
            }
        }
        .font(.subheadline.weight(.semibold))
        .buttonStyle(.plain)
        .foregroundStyle(palette.muted)
    }

    private var draftsShortcut: some View {
        libraryShortcut("Private drafts", icon: "film.stack", action: onDrafts)
            .accessibilityIdentifier("private-drafts-button")
    }

    private var presetsShortcut: some View {
        libraryShortcut("Presets", icon: "square.stack", action: onSetups)
            .accessibilityIdentifier("music-presets-button")
    }

    private var loopsShortcut: some View {
        libraryShortcut("Loops", icon: "repeat", action: onLoops)
            .accessibilityIdentifier("music-loop-shelf")
    }

    private func instrumentsShortcut(_ action: @escaping () -> Void) -> some View {
        libraryShortcut("Instruments", icon: "circle.circle", action: action)
            .accessibilityIdentifier("my-instruments-button")
    }

    private func aiSongsShortcut(_ action: @escaping () -> Void) -> some View {
        libraryShortcut("AI songs", icon: "wand.and.stars", action: action)
            .accessibilityIdentifier("music-ai-songs")
    }

    private func libraryShortcut(_ title: LocalizedStringKey, icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: icon)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.vertical, 6)
                .frame(maxWidth: .infinity, minHeight: 44)
                .contentShape(Rectangle())
        }
        .hoverHighlight()
    }

    /// The four rows of the sound settings, in the sheet and in the wide layout's trailing column. Each
    /// picker opens from its own row: a popover in regular width, today's sheet in compact.
    private var soundSettingsRows: some View {
        StudioSettingsPanel {
            VStack(spacing: 0) {
                instrumentChip
                StudioSettingsDivider()
                keyChip
                StudioSettingsDivider()
                scaleChip
                StudioSettingsDivider()
                progressionChip
            }
        }
    }

    private var soundsSheet: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    StudioSettingsHero(
                        title: engine.selectedSoundFontInstrument.name,
                        key: engine.selectedKey, scale: engine.selectedScale,
                        progression: engine.chordMelodyProgression,
                        instrument: engine.selectedSoundFontInstrument
                    )
                    soundSettingsRows
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
                .frame(maxWidth: 620)
                .frame(maxWidth: .infinity)
            }
            .background(palette.background)
            .navigationTitle("Sound setup")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { showSounds = false }
                        .closesWithEscape()
                }
            }
        }
        .tint(palette.accent)
    }

    private var title: some View {
        VStack(alignment: .leading, spacing: 17) {
            HStack(spacing: 8) {
                Image(systemName: "waveform")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(palette.accent)
                    .accessibilityHidden(true)
                Text("handstrudel")
                    .font(.subheadline.monospaced().weight(.semibold))
                Spacer()
                Button { stopPreview(); openPicker($showAppearance) } label: {
                    Image(systemName: "paintpalette")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.accent)
                        .frame(width: 44, height: 44)
                        .background(palette.surface, in: Circle())
                        .overlay { Circle().strokeBorder(palette.border) }
                }
                .buttonStyle(.plain)
                .hoverHighlight(Circle())
                .accessibilityLabel("Appearance")
                .accessibilityIdentifier("music-appearance")
                .popoverAnchorSource(HomeAnchor.appearance)
            }
            VStack(alignment: .leading, spacing: 7) {
                Text("Play the air.")
                    .font(.system(size: headlineSize, weight: .regular, design: .serif))
                    .tracking(-2)
                    .accessibilityAddTraits(.isHeader)
                Text("Play music with a gesture or a touch.")
                    .font(.subheadline)
                    .foregroundStyle(palette.muted)
            }
        }
    }

    private var heroCard: some View {
        VStack(spacing: 0) {
            instrumentBrowser
            Rectangle().fill(palette.border).frame(height: 1)
            Button {
                stopPreview()
                // Regular width has the settings on screen: bring them into view and outline them instead.
                if columns.isCompact { showSounds = true } else { revealSoundPanel += 1 }
            } label: {
                HStack(spacing: 14) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(engine.selectedSoundFontInstrument.name)
                            .font(.title2.weight(.semibold))
                            .foregroundStyle(palette.ink)
                        Text("\(engine.selectedKey.rawValue) \(engine.selectedScale.displayName)  /  \(engine.chordMelodyProgression.name)")
                            .font(.caption.monospaced())
                            .foregroundStyle(palette.muted)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "slider.horizontal.3")
                        .font(.system(size: 18, weight: .medium))
                        .foregroundStyle(palette.accent)
                        .frame(width: 44, height: 44)
                        .background(palette.accent.opacity(0.09), in: Circle())
                }
                .padding(16)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .hoverHighlight(Rectangle())
            .accessibilityLabel("Change sound")
            .accessibilityValue(engine.selectedSoundFontInstrument.name)
            .disabled(starting)
        }
        .background(palette.surface)
        .clipShape(RoundedRectangle(cornerRadius: 23))
        .overlay { RoundedRectangle(cornerRadius: 23).strokeBorder(palette.border).allowsHitTesting(false) }
    }

    private var browsableInstruments: [SoundFontInstrument] {
        let selected = engine.selectedSoundFontInstrument
        return SOUNDFONT_INSTRUMENTS.filter {
            $0 == selected || ($0.packId.map(storeManager.isUnlocked) ?? true)
        }
    }

    private enum InstrumentPage: Hashable {
        case instrument(String), wrapToFirst, wrapToLast
    }

    private var instrumentBrowser: some View {
        let instruments = browsableInstruments
        let selected = engine.selectedSoundFontInstrument
        let index = instruments.firstIndex(of: selected) ?? 0
        return TabView(selection: Binding(get: { InstrumentPage.instrument(selected.id) }, set: { page in
            switch page {
            case .instrument(let id):
                if let instrument = instruments.first(where: { $0.id == id }) { selectInstrument(instrument) }
            case .wrapToFirst, .wrapToLast:
                // The duplicate page has the same artwork as its destination.
                if let instrument = page == .wrapToFirst ? instruments.first : instruments.last {
                    withTransaction(Transaction(animation: nil)) { selectInstrument(instrument) }
                }
            }
        })) {
            if instruments.count > 1, let last = instruments.last {
                instrumentArtwork(last).tag(InstrumentPage.wrapToLast)
            }
            ForEach(instruments) { instrument in
                instrumentArtwork(instrument).tag(InstrumentPage.instrument(instrument.id))
            }
            if instruments.count > 1, let first = instruments.first {
                instrumentArtwork(first).tag(InstrumentPage.wrapToFirst)
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .never))
        .frame(height: heroFrameHeight)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Sound artwork")
        .accessibilityValue("\(selected.name), \(engine.selectedKey.rawValue) \(engine.selectedScale.displayName), \(engine.chordMelodyProgression.name), \(index + 1) of \(instruments.count)")
        .accessibilityIdentifier("sound-artwork")
        .accessibilityAdjustableAction { direction in
            guard instruments.count > 1 else { return }
            let step: Int
            switch direction {
            case .increment: step = 1
            case .decrement: step = -1
            @unknown default: return
            }
            selectInstrument(instruments[(index + step + instruments.count) % instruments.count])
        }
        // In regular width a tap on the artwork brings the inline sound settings into view.
        .simultaneousGesture(TapGesture().onEnded { revealSoundPanel += 1 },
                             including: columns.isCompact ? .subviews : .all)
        .overlay {
            // Regular width: buttons beside the carousel replace the swipe hint.
            if !columns.isCompact && instruments.count > 1 {
                HStack {
                    carouselStepButton(-1)
                    Spacer(minLength: 0)
                    carouselStepButton(1)
                }
                .padding(.horizontal, 12)
            }
        }
        .overlay(alignment: .top) {
            HStack {
                if columns.isCompact || previewFailed {
                    Text(previewFailed ? "Preview unavailable" : "‹  Swipe instruments  ›")
                        .font(.caption2.monospaced().weight(.semibold))
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(palette.background.opacity(0.9), in: Capsule())
                        .accessibilityHidden(!previewFailed)
                        .allowsHitTesting(false)
                }
                Spacer(minLength: 6)
                Button {
                    if isPreviewing { stopPreview() } else { playPreview(selected) }
                } label: {
                    Image(systemName: isPreviewing ? "stop.fill" : "speaker.wave.2")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(palette.accent)
                        .frame(width: 44, height: 44)
                        .background(palette.background.opacity(0.92), in: Circle())
                        .overlay { Circle().strokeBorder(palette.border) }
                }
                .buttonStyle(.plain)
                .hoverHighlight(Circle())
                .accessibilityLabel(isPreviewing ? "Stop instrument preview" : "Preview instrument")
                .accessibilityIdentifier("studio-instrument-preview")
            }
            .padding(.horizontal, 10)
            .padding(.top, 6)
        }
        .disabled(starting)
    }

    /// The carousel's height. In regular width at accessibility text sizes the larger title and card footer
    /// need room, so the carousel gives up 80 pt (never under 225); the phone keeps 225.
    private var heroFrameHeight: CGFloat {
        guard !columns.isCompact, dynamicTypeSize.isAccessibilitySize else { return columns.heroHeight }
        return max(225, columns.heroHeight - 80)
    }

    private func instrumentArtwork(_ instrument: SoundFontInstrument) -> some View {
        SoundArtwork(instrument: instrument, key: engine.selectedKey,
                     scale: engine.selectedScale, progression: engine.chordMelodyProgression,
                     magnification: columns.artworkScale)
    }

    /// The previous or next instrument of the carousel, for the chevrons and the arrow keys.
    private func stepInstrument(_ step: Int) {
        let instruments = browsableInstruments
        guard instruments.count > 1, !starting else { return }
        let index = instruments.firstIndex(of: engine.selectedSoundFontInstrument) ?? 0
        selectInstrument(instruments[(index + step + instruments.count) % instruments.count])
    }

    private func carouselStepButton(_ step: Int) -> some View {
        Button { stepInstrument(step) } label: {
            Image(systemName: step < 0 ? "chevron.left" : "chevron.right")
                .font(.system(size: 16, weight: .semibold))
                .foregroundStyle(palette.accent)
                .frame(width: LayoutMetrics.minHitTarget, height: LayoutMetrics.minHitTarget)
                .background(palette.background.opacity(0.92), in: Circle())
                .overlay { Circle().strokeBorder(palette.border) }
        }
        .buttonStyle(.plain)
        .hoverHighlight(Circle())
        .accessibilityLabel(step < 0 ? "Previous instrument" : "Next instrument")
        .accessibilityIdentifier(step < 0 ? "home-previous-instrument" : "home-next-instrument")
    }

    private func selectInstrument(_ instrument: SoundFontInstrument) {
        guard instrument != engine.selectedSoundFontInstrument else { return }
        stopPreview()
        engine.selectedSoundFontInstrument = instrument
        playPreview(instrument)
    }

    private func playPreview(_ instrument: SoundFontInstrument) {
        guard !engine.isRunning, !starting else { return }
        stopPreview()
        previewFailed = false
        let notes = SoundArtworkVoice.previewNotes(key: engine.selectedKey, scale: engine.selectedScale,
                                                   progression: engine.chordMelodyProgression)
        isPreviewing = true
        preview = Task { @MainActor in
            // Let another swipe cancel before loading the sampler.
            do {
                try await Task.sleep(for: .milliseconds(120))
                #if DEBUG
                let skipAudio = ProcessInfo.processInfo.arguments.contains("--uitesting")
                #else
                let skipAudio = false
                #endif
                if !skipAudio {
                    guard engine.soundFontEngine.startIfNeeded(program: instrument.program) else {
                        previewFailed = true
                        stopPreview()
                        return
                    }
                    engine.soundFontEngine.setInstrument(program: instrument.program)
                }
                for (i, note) in notes.enumerated() {
                    try Task.checkCancellation()
                    if !skipAudio { engine.soundFontEngine.noteOn(voice: "studio-preview", midi: note, velocity: 0.7) }
                    try await Task.sleep(for: .milliseconds(i == notes.count - 1 ? 570 : 250))
                }
                stopPreview()
            } catch {
                // The caller already released the preview voice when cancelling.
            }
        }
    }

    private func stopPreview() {
        preview?.cancel()
        preview = nil
        isPreviewing = false
        engine.soundFontEngine.hardStop(voice: "studio-preview")
        engine.soundFontEngine.releaseTemporaryVoice("studio-preview")
    }

    private var instrumentChip: some View {
        Button(action: { stopPreview(); openPicker($showInstrumentSheet) }) {
            StudioSettingRow("Instrument", value: engine.selectedSoundFontInstrument.name, icon: "waveform")
        }
        .buttonStyle(.plain)
        .hoverHighlight(Rectangle())
        .accessibilityIdentifier("sounds-instrument")
        .popoverAnchorSource(HomeAnchor.instrument)
        .adaptivePopover(isPresented: pickerPresented($showInstrumentSheet, inSheet: true),
                         size: LayoutMetrics.pickerPopover, arrowEdge: pickerArrowEdge) {
            instrumentPicker
        }
    }

    private var instrumentPicker: some View {
        InstrumentPickerSheet(selected: $engine.selectedSoundFontInstrument,
                              storeManager: storeManager)
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
            .pickerPopoverSurface(palette, when: !columns.isCompact)
    }

    private var progressionChip: some View {
        Button(action: { stopPreview(); openPicker($showProgressionSheet) }) {
            StudioSettingRow("Chords", value: engine.chordMelodyProgression.name, icon: "music.note.list")
        }
        .buttonStyle(.plain)
        .hoverHighlight(Rectangle())
        .accessibilityIdentifier("sounds-progression")
        .popoverAnchorSource(HomeAnchor.progression)
        .adaptivePopover(isPresented: pickerPresented($showProgressionSheet, inSheet: true),
                         size: LayoutMetrics.pickerPopover, arrowEdge: pickerArrowEdge) {
            progressionPicker
        }
    }

    private var progressionPicker: some View {
        ProgressionPickerSheet(selected: $engine.chordMelodyProgression,
                               storeManager: storeManager)
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
            .pickerPopoverSurface(palette, when: !columns.isCompact)
    }

    private var keyChip: some View {
        StudioKeyMenu(selection: $engine.selectedKey)
    }

    /// Scale chip opens a sheet (not a Menu) because premium scales need a
    /// visible lock badge, which SwiftUI menus can't render.
    private var scaleChip: some View {
        Button(action: { stopPreview(); openPicker($showScaleSheet) }) {
            StudioSettingRow("Scale", value: engine.selectedScale.displayName, icon: "pianokeys")
        }
        .buttonStyle(.plain)
        .hoverHighlight(Rectangle())
        .accessibilityIdentifier("scale-picker")
        .popoverAnchorSource(HomeAnchor.scale)
        .adaptivePopover(isPresented: pickerPresented($showScaleSheet, inSheet: true),
                         size: LayoutMetrics.pickerPopover, arrowEdge: pickerArrowEdge) {
            scalePicker
        }
    }

    private var scalePicker: some View {
        ScalePickerSheet(selected: engine.scaleSelection, key: engine.selectedKey,
                         storeManager: storeManager)
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .pickerPopoverSurface(palette, when: !columns.isCompact)
    }

    private var startButton: some View {
        Group {
            if starting {
                HStack(spacing: 10) {
                    ProgressView().tint(palette.accent)
                    Text(status)
                        .font(.caption.monospaced())
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity)
                .frame(minHeight: 54)
                .accessibilityElement(children: .combine)
            } else {
                Button { stopPreview(); onStart() } label: {
                    HStack {
                        Text("Start playing")
                            .multilineTextAlignment(.leading)
                            .fixedSize(horizontal: false, vertical: true)
                        Spacer()
                        Image(systemName: "arrow.up.right")
                            .accessibilityHidden(true)
                    }
                    .padding(.vertical, 8)
                }
                .buttonStyle(StudioActionStyle())
                .hoverLift()
                // Return starts a session while nothing covers Music home (section 1.8).
                .keyboardShortcut(nothingCovers ? KeyboardShortcut.defaultAction : nil)
                .accessibilityIdentifier("start-button")
            }
        }
    }
}

extension View {
    /// Regular width: a picker popover is drawn on the raised surface colour instead of the page's, so it
    /// reads as a popover over Music home and not as a continuation of the page. Compact: unchanged.
    @ViewBuilder
    func pickerPopoverSurface(_ palette: StudioPalette, when regular: Bool) -> some View {
        if regular {
            if #available(iOS 16.4, *) {
                environment(\.studioPalette, palette.raised).tint(palette.accent)
                    .presentationBackground(palette.surface)
            } else {
                environment(\.studioPalette, palette.raised).tint(palette.accent)
            }
        } else {
            self
        }
    }
}

struct StudioSettingsPanel<Content: View>: View {
    @Environment(\.studioPalette) private var palette
    @ViewBuilder var content: Content

    var body: some View {
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(palette.surface, in: RoundedRectangle(cornerRadius: 21))
            .overlay { RoundedRectangle(cornerRadius: 21).strokeBorder(palette.border).allowsHitTesting(false) }
    }
}

struct StudioSettingsDivider: View {
    @Environment(\.studioPalette) private var palette

    var body: some View {
        Rectangle().fill(palette.border).frame(height: 1).padding(.leading, 58)
            .accessibilityHidden(true)
    }
}

struct StudioSettingRow: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.dynamicTypeSize) private var typeSize
    let title: String
    let value: String?
    let icon: String
    let chevron: String

    init(_ title: String, value: String? = nil, icon: String, chevron: String = "chevron.right") {
        self.title = title
        self.value = value
        self.icon = icon
        self.chevron = chevron
    }

    var body: some View {
        HStack(spacing: 11) {
            Image(systemName: icon)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(palette.accent)
                .frame(width: 32, height: 32)
                .background(palette.accent.opacity(0.09), in: RoundedRectangle(cornerRadius: 9))
                .accessibilityHidden(true)
            let layout = typeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 3))
                : AnyLayout(HStackLayout(spacing: 8))
            layout {
                Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(palette.ink)
                    .layoutPriority(1)
                if !typeSize.isAccessibilitySize { Spacer(minLength: 4) }
                if let value {
                    Text(value).font(.subheadline.monospaced())
                        .foregroundStyle(palette.muted)
                        .multilineTextAlignment(typeSize.isAccessibilitySize ? .leading : .trailing)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: chevron)
                .font(.caption.weight(.semibold))
                .foregroundStyle(palette.muted)
                .accessibilityHidden(true)
        }
        .padding(.horizontal, 15)
        .padding(.vertical, 10)
        .frame(minHeight: 54)
        .contentShape(Rectangle())
    }
}

struct StudioKeyMenu: View {
    @Binding var selection: MusicKey

    var body: some View {
        Menu {
            ForEach(MusicKey.allCases) { key in
                Button {
                    selection = key
                } label: {
                    if selection == key { Label(key.rawValue, systemImage: "checkmark") }
                    else { Text(key.rawValue) }
                }
            }
        } label: {
            StudioSettingRow("Key", value: selection.rawValue, icon: "music.note", chevron: "chevron.up.chevron.down")
        }
        .accessibilityIdentifier("studio-key-picker")
    }
}

struct StudioSettingsHero: View {
    @Environment(\.studioPalette) private var palette
    let title: String
    let key: MusicKey
    let scale: Scale
    let progression: ChordProgression?
    let instrument: SoundFontInstrument?

    var body: some View {
        StudioSettingsPanel {
            VStack(alignment: .leading, spacing: 0) {
                if let instrument, let progression {
                    SoundArtwork(instrument: instrument, key: key, scale: scale,
                                 progression: progression, compact: true)
                        .frame(height: 74)
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 5) {
                    Label("CURRENT SOUND", systemImage: "waveform")
                        .font(.caption2.monospaced().weight(.semibold))
                        .tracking(1.6)
                        .foregroundStyle(palette.accent)
                    Text(title)
                        .font(.system(.largeTitle, design: .serif))
                        .foregroundStyle(palette.ink)
                        .accessibilityAddTraits(.isHeader)
                    Text([key.rawValue + " " + scale.displayName, progression?.name].compactMap { $0 }.joined(separator: " / "))
                        .font(.caption.monospaced())
                        .foregroundStyle(palette.muted)
                }
                .padding(.horizontal, 17)
                .padding(.vertical, 13)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(alignment: .trailing) {
                    LinearGradient(colors: [palette.surface, palette.glow.opacity(0.24)], startPoint: .leading, endPoint: .trailing)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: 21))
        }
        .accessibilityIdentifier("studio-current-sound")
    }
}

private struct SoundArtwork: View {
    @Environment(\.studioPalette) private var palette
    let instrument: SoundFontInstrument
    let key: MusicKey
    let scale: Scale
    let progression: ChordProgression
    var compact = false
    /// Above 1 the whole drawing is enlarged, so a taller carousel keeps a phone's proportions.
    var magnification: CGFloat = 1

    var body: some View {
        Canvas { context, size in
            var context = context
            if magnification != 1 { context.scaleBy(x: magnification, y: magnification) }
            let canvas = magnification == 1 ? size
                : CGSize(width: size.width / magnification, height: size.height / magnification)
            let field = compact ? CGSize(width: canvas.width, height: 210) : canvas
            if compact { context.scaleBy(x: 1, y: canvas.height / field.height) }
            drawBackground(context, size: field)
            drawWeave(context, size: field)
            drawScale(context, size: field)
        }
    }

    private func drawBackground(_ context: GraphicsContext, size: CGSize) {
        let field = CGRect(origin: .zero, size: size)
        context.fill(Path(field), with: .radialGradient(
            Gradient(colors: [palette.glow, palette.background]),
            center: CGPoint(x: size.width * 0.55, y: size.height * 0.37),
            startRadius: 0, endRadius: max(size.width * 0.65, size.height)
        ))

        var grid = Path()
        for x in stride(from: 14.0, to: size.width, by: 14) {
            for y in stride(from: 14.0, to: size.height, by: 14) {
                grid.addEllipse(in: CGRect(x: x, y: y, width: 1.3, height: 1.3))
            }
        }
        context.fill(grid, with: .color(palette.muted.opacity(0.27)))
    }

    private func drawWeave(_ context: GraphicsContext, size: CGSize) {
        let voice = SoundArtworkVoice(instrument)
        let phase: Double = Double(key.semitone) * .pi / 6
        let intervals = scale.intervals
        let chords = Array(progression.degrees.prefix(16))
        let left = 17.0
        let width = max(1, Double(size.width) - left * 2)

        for line in 0..<voice.lines {
            let layer = Double(line) / Double(voice.lines - 1)
            var trace = Path()
            for step in 0...120 {
                let t = Double(step) / 120
                let envelope = pow(max(0, sin(t * .pi)), voice.envelope)
                let scalePosition = t * Double(intervals.count - 1)
                let scaleColor = interpolated(intervals, position: scalePosition) / 12
                let chordPosition = t * Double(max(0, chords.count - 1))
                let contour = interpolated(chords, position: chordPosition) / 6
                let base = 105 + (layer - 0.5) * voice.spread
                let shape = (scaleColor - 0.5) * 20 - (contour - 0.5) * 30
                let y = base + shape + voice.wave(t: t, layer: layer, phase: phase) * envelope
                let point = CGPoint(x: left + t * width, y: y)
                if step == 0 { trace.move(to: point) } else { trace.addLine(to: point) }
            }
            context.stroke(trace, with: .linearGradient(
                Gradient(colors: [palette.accent.opacity(0.10), palette.accent.opacity(0.85),
                                  palette.overtone.opacity(0.52)]),
                startPoint: .zero, endPoint: CGPoint(x: size.width, y: size.height * 0.2)
            ), lineWidth: line.isMultiple(of: 6) ? 1.4 : 0.65)
        }
    }

    private func drawScale(_ context: GraphicsContext, size: CGSize) {
        let left = 17.0
        let width = max(1, Double(size.width) - left * 2)
        let selected = Set(scale.intervals.map { ($0 + key.semitone) % 12 })
        for pitch in 0..<12 {
            let height = pitch == key.semitone ? 13.0 : selected.contains(pitch) ? 7 : 2
            let x = left + Double(pitch) * width / 11
            let tick = CGRect(x: x - 1, y: Double(size.height) - 18 - height, width: 2, height: height)
            let color = pitch == key.semitone ? palette.accent : palette.muted.opacity(selected.contains(pitch) ? 0.8 : 0.35)
            context.fill(Path(roundedRect: tick, cornerRadius: 1), with: .color(color))
        }
    }

    private func interpolated(_ values: [Int], position: Double) -> Double {
        guard !values.isEmpty else { return 3 }
        let index = min(Int(position), values.count - 1)
        let raw = position - Double(index)
        let eased = raw * raw * (3 - 2 * raw)
        return Double(values[index]) + Double(values[min(index + 1, values.count - 1)] - values[index]) * eased
    }
}

struct SoundArtworkVoice {
    enum Contour: Equatable { case bow, pulse, pluck, breath, ripple }

    let contour: Contour
    let program: Double
    let lines: Int
    let envelope: Double
    let spread: Double

    static func previewNotes(key: MusicKey, scale: Scale, progression: ChordProgression) -> [Int] {
        guard progression.id != "free", let degree = progression.degrees.first else {
            return Array(scaleNotesOneOctave(key: key, scale: scale).prefix(4))
        }
        let chord = chordNotes(key: key, scale: scale, degree: degree)
        return chord + chord.prefix(1).map { $0 + 12 }
    }

    init(_ instrument: SoundFontInstrument) {
        program = Double(instrument.program)
        switch instrument.category {
        case .strings, .ensemble, .synthPad:
            (contour, lines, envelope, spread) = (.bow, 24, 0.7, 78)
        case .piano, .chromaticPercussion, .percussive:
            (contour, lines, envelope, spread) = (.pulse, 16, 0.45, 92)
        case .guitar, .bass, .ethnic:
            (contour, lines, envelope, spread) = (.pluck, 19, 0.55, 64)
        case .brass, .reed, .pipe:
            (contour, lines, envelope, spread) = (.breath, 20, 1.35, 50)
        default:
            (contour, lines, envelope, spread) = (.ripple, 22, 0.9, 70)
        }
    }

    func wave(t: Double, layer: Double, phase: Double) -> Double {
        let sweep = t * .pi
        let color = phase + program * 0.21
        let carrier = sin(sweep * (2.8 + program.truncatingRemainder(dividingBy: 9) * 0.25) + layer * 2.7 + color)
        let overtone = cos(sweep * (5 + program.truncatingRemainder(dividingBy: 6)) + layer * 4 + color)
        switch contour {
        case .bow: return carrier * 39 + overtone * 11
        case .pulse: return (pow(abs(carrier), 4) * 2 - 1) * (18 + layer * 17) + overtone * 8
        case .pluck: return carrier * 19 + overtone * 28 * (1 - t * 0.7)
        case .breath: return carrier * (23 + layer * 25) + overtone * 5
        case .ripple: return carrier * 25 + overtone * (9 + layer * 17)
        }
    }
}

// MARK: - Shared row bits

/// Small "PRO" pill drawn on locked rows. Kept in one place so instrument,
/// progression, and scale sheets all badge the same way.
private struct ProBadge: View {
    @Environment(\.studioPalette) private var palette
    var body: some View {
        Text("PRO")
            .font(.caption2.monospaced().weight(.semibold))
            .foregroundStyle(palette.accent)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(palette.accent.opacity(0.10), in: Capsule())
    }
}

// MARK: - Picker paywall

private struct PickerPaywallKey: EnvironmentKey {
    static let defaultValue: (() -> Void)? = nil
}

extension EnvironmentValues {
    /// Set by a screen that shows a picker as a popover (regular width): it closes the popover and presents
    /// the paywall itself, as a page sheet. A sheet presented from inside a popover stays a small form sheet
    /// whatever its sizing, which cut off the plan cards. Not set: the picker presents its own paywall sheet.
    var pickerPaywall: (() -> Void)? {
        get { self[PickerPaywallKey.self] }
        set { self[PickerPaywallKey.self] = newValue }
    }
}

// MARK: - Instrument picker sheet

struct InstrumentPickerSheet: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.layoutContext) private var layout
    @Environment(\.pickerPaywall) private var pickerPaywall
    @Binding var selected: SoundFontInstrument
    @ObservedObject var storeManager: StoreManager
    @Environment(\.dismiss) private var dismiss
    @State private var category: GMCategory
    @State private var showPaywall = false

    private func askForPro() {
        if let pickerPaywall { pickerPaywall() } else { showPaywall = true }
    }

    init(selected: Binding<SoundFontInstrument>, storeManager: StoreManager) {
        self._selected = selected
        self.storeManager = storeManager
        self._category = State(initialValue: selected.wrappedValue.category)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(GMCategory.allCases) { cat in
                            categoryChip(cat)
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                }
                .background(palette.surface)

                List(SOUNDFONT_INSTRUMENTS.filter { $0.category == category }) { inst in
                    row(for: inst)
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
            .background(palette.background)
            .navigationTitle("Instrument")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() }.closesWithEscape() } }
            .sheet(isPresented: $showPaywall) {
                proPaywall(storeManager: storeManager)
                    // Regular width: a whole page sheet, tall enough for the plan cards and their buttons.
                    .presentationDetents(layout.isRegular ? [.large] : [.medium, .large])
                    .regularSheetSizing(.page, when: layout.isRegular)
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func row(for inst: SoundFontInstrument) -> some View {
        let locked = inst.isPremium && !storeManager.isUnlocked(inst.packId ?? "")
        return Button(action: {
            if locked {
                askForPro()
            } else {
                selected = inst
                dismiss()
            }
        }) {
            HStack(spacing: 12) {
                Text(inst.name)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(locked ? palette.muted : palette.ink)
                if locked { ProBadge() }
                Spacer()
                if selected.id == inst.id && !locked {
                    Image(systemName: "checkmark")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(palette.accent)
                }
            }
        }
        .listRowBackground(palette.background)
        .accessibilityIdentifier("instrument-\(inst.id)")
    }

    private func categoryChip(_ cat: GMCategory) -> some View {
        let isActive = category == cat
        return Button(action: { category = cat }) {
            pickerCategory(cat.displayName, selected: isActive, palette: palette)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isActive ? .isSelected : [])
    }
}

// MARK: - Progression picker sheet

struct ProgressionPickerSheet: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.layoutContext) private var layout
    @Environment(\.pickerPaywall) private var pickerPaywall
    @Binding var selected: ChordProgression
    @ObservedObject var storeManager: StoreManager
    @Environment(\.dismiss) private var dismiss
    @State private var category: ProgressionCategory
    @State private var showPaywall = false

    private func askForPro() {
        if let pickerPaywall { pickerPaywall() } else { showPaywall = true }
    }

    init(selected: Binding<ChordProgression>, storeManager: StoreManager) {
        self._selected = selected
        self.storeManager = storeManager
        let cat = selected.wrappedValue.category
        self._category = State(initialValue: cat == .custom ? .essentials : cat)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(ProgressionCategory.allCases.filter { $0 != .custom }) { cat in
                            categoryChip(cat)
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                }
                .background(palette.surface)

                List(CHORD_PROGRESSIONS.filter { $0.category == category }) { prog in
                    row(for: prog)
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
            }
            .background(palette.background)
            .navigationTitle("Chord Progression")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() }.closesWithEscape() } }
            .sheet(isPresented: $showPaywall) {
                proPaywall(storeManager: storeManager)
                    // Regular width: a whole page sheet, tall enough for the plan cards and their buttons.
                    .presentationDetents(layout.isRegular ? [.large] : [.medium, .large])
                    .regularSheetSizing(.page, when: layout.isRegular)
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func row(for prog: ChordProgression) -> some View {
        let locked = prog.isPremium && !storeManager.isUnlocked(prog.packId ?? "")
        return Button(action: {
            if locked {
                askForPro()
            } else {
                selected = prog
                dismiss()
            }
        }) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(prog.name)
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(locked ? palette.muted : palette.ink)
                    Text("\(prog.degrees.count) chords")
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                }
                if locked { ProBadge() }
                Spacer()
                if selected.id == prog.id && !locked {
                    Image(systemName: "checkmark")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(palette.accent)
                }
            }
        }
        .listRowBackground(palette.background)
    }

    private func categoryChip(_ cat: ProgressionCategory) -> some View {
        let isActive = category == cat
        return Button(action: { category = cat }) {
            pickerCategory(cat.displayName, selected: isActive, palette: palette)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isActive ? .isSelected : [])
    }
}

// MARK: - Scale picker sheet

extension EngineController {
    var scaleSelection: Binding<Scale> {
        Binding(get: { self.selectedScale }, set: { self.selectScale($0) })
    }
}

struct ScalePickerSheet: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.layoutContext) private var layout
    @Binding var selected: Scale
    let key: MusicKey
    @ObservedObject var storeManager: StoreManager
    @Environment(\.dismiss) private var dismiss
    @Environment(\.pickerPaywall) private var pickerPaywall
    @State private var showPaywall = false
    @State private var editor: ScaleEditorRequest?
    @State private var saved = PersistenceManager.shared.loadCustomScales()

    private var hasPro: Bool { storeManager.isUnlocked("pro") }

    private func askForPro() {
        if let pickerPaywall { pickerPaywall() } else { showPaywall = true }
    }

    var body: some View {
        NavigationStack {
            List {
                Section("Your scales") {
                    Button {
                        if hasPro { editor = ScaleEditorRequest() }
                        else { askForPro() }
                    } label: {
                        HStack {
                            Label("Create Custom Scale", systemImage: "plus.circle")
                            Spacer()
                            if !hasPro { ProBadge() }
                        }
                    }
                    .accessibilityIdentifier("create-custom-scale")
                    .listRowBackground(palette.background)
                    ForEach(saved) { scale in
                        row(for: .custom(scale))
                            .swipeActions {
                                Button("Delete", systemImage: "trash", role: .destructive) { remove(scale) }
                                Button("Edit", systemImage: "pencil") {
                                    if hasPro { editor = ScaleEditorRequest(scale: scale) }
                                    else { askForPro() }
                                }
                                .tint(palette.accent)
                            }
                            // Secondary click in regular width offers what the swipe offers.
                            .regularContextMenu {
                                Button("Edit", systemImage: "pencil") {
                                    if hasPro { editor = ScaleEditorRequest(scale: scale) }
                                    else { askForPro() }
                                }
                                Button("Delete", systemImage: "trash", role: .destructive) { remove(scale) }
                            }
                    }
                }
                Section("Built-in scales") {
                    ForEach(Scale.allCases) { row(for: $0) }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .background(palette.background)
            .navigationTitle("Scale")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() }.closesWithEscape() } }
            // A sheet, not a popover: the picker is itself a popover in regular width, and a popover opened
            // from it would hang off its edge. On iPad this sheet is a centred form sheet.
            .sheet(item: $editor) { request in
                CustomScaleEditor(key: key, existing: request.scale, seed: selected.intervals) { scale in
                    guard hasPro, PersistenceManager.shared.saveCustomScale(scale) else { return false }
                    selected = .custom(scale)
                    saved = PersistenceManager.shared.loadCustomScales()
                    return true
                }
            }
            .sheet(isPresented: $showPaywall) {
                proPaywall(storeManager: storeManager)
                    // Regular width: a whole page sheet, tall enough for the plan cards and their buttons.
                    .presentationDetents(layout.isRegular ? [.large] : [.medium, .large])
                    .regularSheetSizing(.page, when: layout.isRegular)
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func row(for scale: Scale) -> some View {
        let locked = scale.isPremium && !hasPro
        return Button(action: {
            if locked {
                askForPro()
            } else {
                selected = scale
                dismiss()
            }
        }) {
            HStack(spacing: 12) {
                Text(scale.displayName)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(locked ? palette.muted : palette.ink)
                if locked { ProBadge() }
                Spacer()
                if selected == scale && !locked {
                    Image(systemName: "checkmark")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundStyle(palette.accent)
                }
            }
        }
        .listRowBackground(palette.background)
    }

    private func remove(_ scale: CustomScale) {
        PersistenceManager.shared.removeCustomScale(scale.id)
        saved.removeAll { $0.id == scale.id }
        if selected.customScale?.id == scale.id { selected = .pentatonic }
    }
}

private struct ScaleEditorRequest: Identifiable {
    let id = UUID()
    var scale: CustomScale? = nil
}

private struct CustomScaleEditor: View {
    @Environment(\.studioPalette) private var palette
    @Environment(\.layoutContext) private var layout
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var notes: Set<Int>
    @State private var saveFailed = false
    private let key: MusicKey
    private let scaleID: UUID
    private let onSave: (CustomScale) -> Bool

    init(key: MusicKey, existing: CustomScale?, seed: [Int], onSave: @escaping (CustomScale) -> Bool) {
        self.key = key
        scaleID = existing?.id ?? UUID()
        self.onSave = onSave
        _name = State(initialValue: existing?.name ?? "")
        _notes = State(initialValue: Set(existing?.intervals ?? seed))
    }

    private var scale: CustomScale? { CustomScale(id: scaleID, name: name, intervals: notes.sorted()) }

    var body: some View {
        NavigationStack {
            Form {
                Section("Name") {
                    TextField("My scale", text: $name)
                        .accessibilityIdentifier("custom-scale-name")
                }
                Section {
                    LazyVGrid(columns: noteColumns, spacing: 10) {
                        ForEach(0..<12) { interval in
                            noteButton(interval)
                        }
                    }
                } header: {
                    Text("Notes in \(key.rawValue)")
                } footer: {
                    Text("Keep the root and select at least two more notes. Your pattern follows you when you change key.")
                }
                if saveFailed {
                    Text("Couldn't save the scale. You can keep up to \(PersistenceManager.customScaleLimit) custom scales.")
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Custom Scale")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.closesWithEscape() }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save & Use") {
                        guard let scale else { return }
                        if onSave(scale) { dismiss() }
                        else { saveFailed = true }
                    }
                    .disabled(scale == nil)
                }
            }
        }
        .tint(palette.accent)
    }

    /// Three columns on a phone; in regular width as many 72 to 110 pt columns as the popover holds.
    private var noteColumns: [GridItem] {
        layout.isRegular ? [GridItem(.adaptive(minimum: 72, maximum: 110))]
            : Array(repeating: GridItem(.flexible()), count: 3)
    }

    private func noteButton(_ interval: Int) -> some View {
        let included = notes.contains(interval)
        let note = pitchClassName(60 + key.semitone + interval)
        return Button {
            if included { notes.remove(interval) }
            else { notes.insert(interval) }
        } label: {
            Label(note, systemImage: interval == 0 ? "lock.fill" : included ? "checkmark.circle.fill" : "circle")
                .font(.subheadline.monospaced().weight(.semibold))
                .foregroundStyle(included ? palette.onAccent : palette.ink)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(included ? palette.accent : palette.surface, in: RoundedRectangle(cornerRadius: 10))
        }
        .buttonStyle(.plain)
        .disabled(interval == 0)
        .accessibilityLabel(interval == 0 ? "\(note), root" : note)
        .accessibilityAddTraits(included ? .isSelected : [])
        .accessibilityIdentifier("custom-scale-note-\(interval)")
    }
}

private func pickerCategory(_ title: String, selected: Bool, palette: StudioPalette) -> some View {
    Text(title)
        .font(.subheadline.weight(.medium))
        .foregroundStyle(selected ? palette.onAccent : palette.ink)
        .padding(.horizontal, 13)
        .padding(.vertical, 7)
        .background(selected ? palette.accent : palette.ink.opacity(0.06), in: Capsule())
        .frame(minHeight: 44)
        .contentShape(Rectangle())
}
