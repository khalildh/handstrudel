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

    @State private var showSounds = false
    @State private var showAppearance = false
    @State private var showInstrumentSheet = false
    @State private var showProgressionSheet = false
    @State private var showScaleSheet = false
    @State private var preview: Task<Void, Never>?
    @State private var isPreviewing = false
    @State private var previewFailed = false
    @ScaledMetric(relativeTo: .largeTitle) private var headlineSize = 51.0

    var body: some View {
        VStack(spacing: 0) {
            studioContent
            VStack(alignment: .leading, spacing: 8) {
                if status.hasPrefix("error:") {
                    Text(status).font(.footnote).foregroundStyle(.orange)
                }
                startButton
            }
            .padding(.horizontal, 22)
            .padding(.vertical, 12)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
            .layoutPriority(1)
        }
        .background(palette.background.ignoresSafeArea())
        .foregroundStyle(palette.ink)
        .tint(palette.accent)
        .onChange(of: scenePhase) { if $0 != .active { stopPreview() } }
        .onChange(of: starting) { if $0 { stopPreview() } }
        .onDisappear { stopPreview() }
        .sheet(isPresented: $showAppearance) { StudioThemePicker() }
        .sheet(isPresented: $showSounds) {
            soundsSheet
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .task {
            if storeManager.products.isEmpty {
                await storeManager.loadProducts()
            }
        }
    }

    private var studioContent: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                title
                if let dailyCard { dailyCard }
                heroCard
                libraryShortcuts
            }
            .padding(.horizontal, 22)
            .padding(.top, 18)
            .padding(.bottom, 12)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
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
                }
            }
        }
        .tint(palette.accent)
        .sheet(isPresented: $showInstrumentSheet) {
            InstrumentPickerSheet(selected: $engine.selectedSoundFontInstrument,
                                  storeManager: storeManager)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showProgressionSheet) {
            ProgressionPickerSheet(selected: $engine.chordMelodyProgression,
                                   storeManager: storeManager)
                .presentationDetents([.large])
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $showScaleSheet) {
            ScalePickerSheet(selected: engine.scaleSelection, key: engine.selectedKey,
                             storeManager: storeManager)
                .presentationDetents([.medium, .large])
                .presentationDragIndicator(.visible)
        }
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
                Button { stopPreview(); showAppearance = true } label: {
                    Image(systemName: "paintpalette")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(palette.accent)
                        .frame(width: 44, height: 44)
                        .background(palette.surface, in: Circle())
                        .overlay { Circle().strokeBorder(palette.border) }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Appearance")
                .accessibilityIdentifier("music-appearance")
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
            Button { stopPreview(); showSounds = true } label: {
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
        .frame(height: 225)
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
        .overlay(alignment: .top) {
            HStack {
                Text(previewFailed ? "Preview unavailable" : "‹  Swipe instruments  ›")
                    .font(.caption2.monospaced().weight(.semibold))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(palette.background.opacity(0.9), in: Capsule())
                    .accessibilityHidden(!previewFailed)
                    .allowsHitTesting(false)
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
                .accessibilityLabel(isPreviewing ? "Stop instrument preview" : "Preview instrument")
                .accessibilityIdentifier("studio-instrument-preview")
            }
            .padding(.horizontal, 10)
            .padding(.top, 6)
        }
        .disabled(starting)
    }

    private func instrumentArtwork(_ instrument: SoundFontInstrument) -> some View {
        SoundArtwork(instrument: instrument, key: engine.selectedKey,
                     scale: engine.selectedScale, progression: engine.chordMelodyProgression)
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
        Button(action: { showInstrumentSheet = true }) {
            StudioSettingRow("Instrument", value: engine.selectedSoundFontInstrument.name, icon: "waveform")
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("sounds-instrument")
    }

    private var progressionChip: some View {
        Button(action: { showProgressionSheet = true }) {
            StudioSettingRow("Chords", value: engine.chordMelodyProgression.name, icon: "music.note.list")
        }
        .buttonStyle(.plain)
    }

    private var keyChip: some View {
        StudioKeyMenu(selection: $engine.selectedKey)
    }

    /// Scale chip opens a sheet (not a Menu) because premium scales need a
    /// visible lock badge, which SwiftUI menus can't render.
    private var scaleChip: some View {
        Button(action: { showScaleSheet = true }) {
            StudioSettingRow("Scale", value: engine.selectedScale.displayName, icon: "pianokeys")
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("scale-picker")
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
                .accessibilityIdentifier("start-button")
            }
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

    var body: some View {
        Canvas { context, size in
            var context = context
            let field = compact ? CGSize(width: size.width, height: 210) : size
            if compact { context.scaleBy(x: 1, y: size.height / field.height) }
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

// MARK: - Instrument picker sheet

struct InstrumentPickerSheet: View {
    @Environment(\.studioPalette) private var palette
    @Binding var selected: SoundFontInstrument
    @ObservedObject var storeManager: StoreManager
    @Environment(\.dismiss) private var dismiss
    @State private var category: GMCategory
    @State private var showPaywall = false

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
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .sheet(isPresented: $showPaywall) {
                proPaywall(storeManager: storeManager)
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func row(for inst: SoundFontInstrument) -> some View {
        let locked = inst.isPremium && !storeManager.isUnlocked(inst.packId ?? "")
        return Button(action: {
            if locked {
                showPaywall = true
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
    @Binding var selected: ChordProgression
    @ObservedObject var storeManager: StoreManager
    @Environment(\.dismiss) private var dismiss
    @State private var category: ProgressionCategory
    @State private var showPaywall = false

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
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .sheet(isPresented: $showPaywall) {
                proPaywall(storeManager: storeManager)
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func row(for prog: ChordProgression) -> some View {
        let locked = prog.isPremium && !storeManager.isUnlocked(prog.packId ?? "")
        return Button(action: {
            if locked {
                showPaywall = true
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
    @Binding var selected: Scale
    let key: MusicKey
    @ObservedObject var storeManager: StoreManager
    @Environment(\.dismiss) private var dismiss
    @State private var showPaywall = false
    @State private var editor: ScaleEditorRequest?
    @State private var saved = PersistenceManager.shared.loadCustomScales()

    private var hasPro: Bool { storeManager.isUnlocked("pro") }

    var body: some View {
        NavigationStack {
            List {
                Section("Your scales") {
                    Button {
                        if hasPro { editor = ScaleEditorRequest() }
                        else { showPaywall = true }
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
                                    else { showPaywall = true }
                                }
                                .tint(palette.accent)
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
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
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
                    .presentationDetents([.medium, .large])
                    .presentationDragIndicator(.visible)
            }
        }
    }

    private func row(for scale: Scale) -> some View {
        let locked = scale.isPremium && !hasPro
        return Button(action: {
            if locked {
                showPaywall = true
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
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 3), spacing: 10) {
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
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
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
